//! Spotify session and AAudio output. A dropped command sender cancels the session.
use jni::{
    JNIEnv,
    objects::{JClass, JString},
    sys::jint,
};
use librespot_core::{
    SpotifyUri, authentication::Credentials, config::SessionConfig, session::Session,
};
use librespot_playback::{
    audio_backend::{Sink, SinkError, SinkResult},
    config::PlayerConfig,
    convert::Converter,
    decoder::AudioPacket,
    mixer::NoOpVolume,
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

struct Stream {
    command: mpsc::UnboundedSender<i32>,
    state: Arc<AtomicI32>,
    position: Arc<AtomicU32>,
}
static ACTIVE: Mutex<Option<Stream>> = Mutex::new(None);

#[unsafe(no_mangle)]
pub extern "system" fn Java_me_paolino_spotifast_PlaybackService_startStream(
    mut env: JNIEnv,
    _: JClass,
    token: JString,
    uri: JString,
    cache: JString,
) -> jint {
    let Ok(token) = env.get_string(&token).map(String::from) else {
        return 0;
    };
    let Ok(cache) = env.get_string(&cache).map(String::from) else {
        return 0;
    };
    let Ok(text) = env.get_string(&uri).map(String::from) else {
        return 0;
    };
    let Ok(track @ SpotifyUri::Track { .. }) = SpotifyUri::from_uri(&text) else {
        return 0;
    };
    let (command, mut commands) = mpsc::unbounded_channel();
    let state = Arc::new(AtomicI32::new(LOADING));
    let position = Arc::new(AtomicU32::new(0));
    let stream = Stream {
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
            let session = Session::new(SessionConfig { tmp_dir: cache.into(), client_id: "65b708073fc0480ea92a077233ca87bd".into(), ..Default::default() }, audio_cache);
            let started = tokio::time::timeout(Duration::from_secs(25), session.connect(Credentials::with_access_token(token), false)).await;
            if !matches!(started, Ok(Ok(()))) {
                state.store(FAILED, Ordering::Release); session.shutdown(); return;
            }
            if commands.is_closed() { session.shutdown(); return; }
            let config = PlayerConfig { position_update_interval: Some(Duration::from_millis(250)), ..Default::default() };
            let player = Player::new(config, session.clone(), Box::new(NoOpVolume), || Box::new(Output::new()));
            let mut events = player.get_player_event_channel();
            player.load(track, true, 0);
            loop {
                tokio::select! {
                    cmd = commands.recv() => match cmd {
                        None => break,
                        Some(-1) => player.pause(),
                        Some(-2) => player.play(),
                        Some(ms) if ms >= 0 => player.seek(ms as u32),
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
                        Some(PlayerEvent::EndOfTrack { .. }) => {state.store(ENDED, Ordering::Release); break;}
                        None | Some(PlayerEvent::Unavailable { .. } | PlayerEvent::AudioKeyUnavailable { .. } | PlayerEvent::Stopped { .. }) => {state.store(FAILED, Ordering::Release); break;}
                        _ => (),
                    }
                }
            }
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
        other => i32::from(stream.command.send(other).is_ok()),
    }
}
