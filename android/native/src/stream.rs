//! Spotify session and AAudio output. A dropped command sender cancels the session.
use jni::{
    JNIEnv,
    objects::{JClass, JString},
    sys::jint,
};
use librespot_connect::{ConnectConfig, LoadRequest, LoadRequestOptions, Spirc};
use librespot_core::{
    SpotifyUri, authentication::Credentials, config::SessionConfig, session::Session,
};
use librespot_playback::mixer::Mixer;
use librespot_playback::{
    audio_backend::{Sink, SinkError, SinkResult},
    config::PlayerConfig,
    convert::Converter,
    decoder::AudioPacket,
    mixer,
    player::{Player, PlayerEvent},
};
use ndk::audio::{AudioFormat, AudioStream, AudioStreamBuilder};
use std::sync::{
    Arc, Mutex,
    atomic::{AtomicI32, AtomicU32, Ordering},
};
use std::time::Duration;
use tokio::sync::mpsc;

const LOADING: i32 = 1;
const PLAYING: i32 = 2;
const PAUSED: i32 = 3;
const ENDED: i32 = 4;
const FAILED: i32 = 5;

static EQ: std::sync::LazyLock<crate::eq::SharedEq> = std::sync::LazyLock::new(crate::eq::shared);

struct Output {
    stream: Option<AudioStream>,
    eq: crate::eq::Processor,
    limiter: crate::limiter::Limiter,
}

impl Output {
    fn new() -> Self {
        Self {
            stream: None,
            eq: crate::eq::Processor::new(EQ.clone()),
            limiter: crate::limiter::Limiter::new(44100.0),
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_me_paolino_spotifast_PlayerActivity_presetNames(
    env: JNIEnv,
    _: JClass,
) -> jni::sys::jstring {
    let names = crate::eq::PRESETS
        .iter()
        .map(|p| p.name)
        .collect::<Vec<_>>()
        .join("\n");
    env.new_string(names)
        .map_or(std::ptr::null_mut(), |s| s.into_raw())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_me_paolino_spotifast_PlayerActivity_setPreset(
    _: JNIEnv,
    _: JClass,
    index: jint,
) {
    if let Some(preset) = crate::eq::PRESETS.get(index as usize)
        && let Ok(mut settings) = EQ.lock()
    {
        settings.on = index != 0;
        settings.bands_db = preset.bands_db;
    }
}

impl Sink for Output {
    fn start(&mut self) -> SinkResult<()> {
        let stream = AudioStreamBuilder::new()
            .and_then(|b| {
                b.channel_count(2)
                    .sample_rate(44100)
                    .format(AudioFormat::PCM_Float)
                    .open_stream()
            })
            .map_err(|e| SinkError::ConnectionRefused(e.to_string()))?;
        stream
            .request_start()
            .map_err(|e| SinkError::StateChange(e.to_string()))?;
        self.stream = Some(stream);
        Ok(())
    }

    fn stop(&mut self) -> SinkResult<()> {
        self.stream.take();
        Ok(())
    }

    fn write(&mut self, packet: AudioPacket, converter: &mut Converter) -> SinkResult<()> {
        let AudioPacket::Samples(mut samples) = packet else {
            return Err(SinkError::InvalidParams("expected PCM".into()));
        };
        let stream = self
            .stream
            .as_ref()
            .ok_or_else(|| SinkError::NotConnected("AAudio".into()))?;
        self.eq.process(&mut samples);
        self.limiter.process(&mut samples, 1.0);
        let samples = converter.f64_to_f32(&samples);
        let mut remaining = samples.as_slice();
        while remaining.len() >= 2 {
            let frames = i32::try_from(remaining.len() / 2)
                .map_err(|_| SinkError::InvalidParams("packet too large".into()))?;
            // The stream has two f32 samples per frame. AAudio consumes them before returning.
            let written = unsafe { stream.write(remaining.as_ptr().cast(), frames, 1_000_000_000) }
                .map_err(|e| SinkError::OnWrite(e.to_string()))?;
            if written == 0 || written > frames as u32 {
                return Err(SinkError::OnWrite("AAudio stalled".into()));
            }
            remaining = &remaining[written as usize * 2..];
        }
        Ok(())
    }
}

enum Action {
    Transport(i32),
    Load(SpotifyUri),
    Queue(SpotifyUri),
}

fn load(spirc: &Spirc, uri: SpotifyUri) -> Result<(), librespot_core::Error> {
    let options = LoadRequestOptions {
        start_playing: true,
        ..Default::default()
    };
    let request = match uri {
        SpotifyUri::Track { .. } => LoadRequest::from_tracks(vec![uri.to_uri()], options),
        _ => LoadRequest::from_context_uri(uri.to_uri(), options),
    };
    spirc.activate()?;
    spirc.load(request)
}

struct Stream {
    command: mpsc::UnboundedSender<Action>,
    state: Arc<AtomicI32>,
    position: Arc<AtomicU32>,
    metadata: Arc<Mutex<String>>,
}
static ACTIVE: Mutex<Option<Stream>> = Mutex::new(None);

#[unsafe(no_mangle)]
pub extern "system" fn Java_me_paolino_spotifast_PlaybackService_startStream(
    mut env: JNIEnv,
    _: JClass,
    token: JString,
    uri: JString,
    cache: JString,
    device: JString,
) -> jint {
    let Ok(device_id) = env.get_string(&device).map(String::from) else {
        return 0;
    };
    let Ok(token) = env.get_string(&token).map(String::from) else {
        return 0;
    };
    let Ok(cache) = env.get_string(&cache).map(String::from) else {
        return 0;
    };
    let Ok(text) = env.get_string(&uri).map(String::from) else {
        return 0;
    };
    let Ok(track) = SpotifyUri::from_uri(&text) else {
        return 0;
    };
    let (command, mut commands) = mpsc::unbounded_channel();
    let state = Arc::new(AtomicI32::new(LOADING));
    let position = Arc::new(AtomicU32::new(0));
    let metadata = Arc::new(Mutex::new(String::new()));
    let stream = Stream {
        metadata: metadata.clone(),
        command,
        state: state.clone(),
        position: position.clone(),
    };
    let worker = std::thread::Builder::new().name("spotify-stream".into()).spawn(move || {
        let Ok(runtime) = tokio::runtime::Builder::new_current_thread().enable_all().build() else {
            state.store(FAILED, Ordering::Release); return;
        };
        runtime.block_on(async {
            let audio_cache = librespot_core::cache::Cache::new(None, None, Some(std::path::Path::new(&cache).join("spotify-audio")), Some(128 * 1024 * 1024)).ok();
            let session = Session::new(SessionConfig { device_id, tmp_dir: cache.into(), client_id: "65b708073fc0480ea92a077233ca87bd".into(), ..Default::default() }, audio_cache);
            let config = PlayerConfig {
                position_update_interval: Some(Duration::from_millis(250)),
                ..Default::default()
            };
            let Ok(mixer) = mixer::softmixer::SoftMixer::open(mixer::MixerConfig::default()) else {
                state.store(FAILED, Ordering::Release); return;
            };
            let mixer = Arc::new(mixer);
            let player = Player::new(config, session.clone(), mixer.get_soft_volume(), || Box::new(Output::new()));
            let mut events = player.get_player_event_channel();
            let connect = ConnectConfig {
                name: "Spotifast Android".into(),
                device_type: librespot_core::config::DeviceType::Smartphone,
                ..Default::default()
            };
            let connecting = Spirc::new(connect, session.clone(), Credentials::with_access_token(token), player.clone(), mixer);
            let Ok(Ok((spirc, task))) = tokio::time::timeout(Duration::from_secs(30), connecting).await else {
                state.store(FAILED, Ordering::Release); session.shutdown(); return;
            };
            if commands.is_closed() || load(&spirc, track).is_err() {
                state.store(FAILED, Ordering::Release); session.shutdown(); return;
            }
            let mut connect_task = tokio::spawn(task);
            loop {
                tokio::select! {
                    _ = &mut connect_task => { state.store(FAILED, Ordering::Release); break; }
                    cmd = commands.recv() => match cmd {
                        None => break,
                        Some(Action::Transport(-1)) => { let _ = spirc.pause(); }
                        Some(Action::Transport(-2)) => { let _ = spirc.play(); }
                        Some(Action::Transport(-6)) => { let _ = spirc.next(); }
                        Some(Action::Transport(-7)) => { let _ = spirc.prev(); }
                        Some(Action::Transport(ms)) if ms >= 0 => { let _ = spirc.set_position_ms(ms as u32); }
                        Some(Action::Queue(uri)) => { let _ = spirc.add_to_queue(uri); }
                        Some(Action::Load(uri)) => { let _ = load(&spirc, uri); }
                        _ => (),
                    },
                    evt = events.recv() => match evt {
                        Some(PlayerEvent::Playing { position_ms, .. }) => {
                            position.store(position_ms, Ordering::Release); state.store(PLAYING, Ordering::Release);
                        }
                        Some(PlayerEvent::Paused { position_ms, .. }) => {
                            position.store(position_ms, Ordering::Release); state.store(PAUSED, Ordering::Release);
                        }
                        Some(PlayerEvent::PositionChanged { position_ms, .. } | PlayerEvent::Seeked { position_ms, .. }) => position.store(position_ms, Ordering::Release),
                        Some(PlayerEvent::TrackChanged { audio_item }) => {
                            let artist = match &audio_item.unique_fields {
                                librespot_metadata::audio::UniqueFields::Track { artists, .. } =>
                                    artists.0.iter().map(|artist| artist.name.as_str()).collect::<Vec<_>>().join(", "),
                                _ => String::new(),
                            };
                            let cover = audio_item.covers.iter().find(|image| image.width <= 640)
                                .or_else(|| audio_item.covers.first()).map(|image| image.url.as_str());
                            *metadata.lock().unwrap() = serde_json::json!({
                                "name": audio_item.name, "uri": audio_item.uri, "duration": audio_item.duration_ms,
                                "artist": artist, "cover": cover,
                            }).to_string();
                        }
                        Some(PlayerEvent::Stopped { .. }) => {state.store(ENDED, Ordering::Release); break;}
                        None | Some(PlayerEvent::Unavailable { .. } | PlayerEvent::AudioKeyUnavailable { .. }) => {state.store(FAILED, Ordering::Release); break;}
                        _ => (),
                    }
                }
            }
            let _ = spirc.shutdown();
            player.stop();
            session.shutdown();
        });
    });
    if worker.is_err() {
        return 0;
    }
    *ACTIVE.lock().unwrap() = Some(stream);
    1
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_me_paolino_spotifast_PlaybackService_streamCommand(
    _: JNIEnv,
    _: JClass,
    cmd: jint,
) -> jint {
    let mut active = ACTIVE.lock().unwrap();
    if cmd == -3 {
        active.take();
        return 0;
    }
    let Some(stream) = active.as_ref() else {
        return 0;
    };
    match cmd {
        -4 => stream.state.load(Ordering::Acquire),
        -5 => stream.position.load(Ordering::Acquire) as jint,
        other => i32::from(stream.command.send(Action::Transport(other)).is_ok()),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_me_paolino_spotifast_PlaybackService_changeTrack(
    mut env: JNIEnv,
    _: JClass,
    input: JString,
    queue: jni::sys::jboolean,
) -> jint {
    let Ok(input) = env.get_string(&input).map(String::from) else {
        return 0;
    };
    let Ok(uri) = SpotifyUri::from_uri(&input) else {
        return 0;
    };
    let action = if queue != 0 {
        Action::Queue(uri)
    } else {
        Action::Load(uri)
    };
    i32::from(
        ACTIVE
            .lock()
            .unwrap()
            .as_ref()
            .is_some_and(|s| s.command.send(action).is_ok()),
    )
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_me_paolino_spotifast_PlaybackService_streamMetadata(
    env: JNIEnv,
    _: JClass,
) -> jni::sys::jstring {
    let active = ACTIVE.lock().unwrap();
    let value = active
        .as_ref()
        .map(|s| s.metadata.lock().unwrap().clone())
        .unwrap_or_default();
    env.new_string(value)
        .map_or(std::ptr::null_mut(), |s| s.into_raw())
}
