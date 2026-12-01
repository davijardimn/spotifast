package me.paolino.spotifast;

import android.app.*;
import android.content.*;
import android.media.*;
import android.media.session.*;
import android.net.Uri;
import android.os.*;

/** Owns the decoder independently of the visible lyrics view. */
public final class PlaybackService extends Service {
    static { System.loadLibrary("spotifast_android"); }
    static final String STREAM = "me.paolino.spotifast.STREAM";
    private static native int startStream(String token, String track, String cacheDir, String deviceId);
    private static native int changeTrack(String uri, boolean queue);
    private static native String streamMetadata();
    private String currentMetadata = "";
    private String currentTitle = "";
    private String currentArtist = "";
    private String currentCover = "";
    private int currentDuration;
    private long trackRevision;
    private String lastRecorded = "";
    private static native int streamCommand(int command);
    private boolean streaming;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int lastState;
    private final Runnable pollStream = new Runnable() {
        @Override public void run() {
            if (!streaming) return;
            int state = streamCommand(-4);
            if (state == 4 || state == 5) {
                finishPlayback();
                message = state == 4 ? "Faixa concluída" : "Spotify não conseguiu reproduzir a faixa. Verifique a conta, a conexão e a disponibilidade.";
                return;
            }
            String metadata = streamMetadata();
            if (metadata != null && !metadata.isEmpty() && (!metadata.equals(currentMetadata) || (state == 2 && !metadata.equals(lastRecorded)))) {
                try {
                    org.json.JSONObject item = new org.json.JSONObject(metadata);
                    currentMetadata = metadata;
                    currentTitle = item.getString("name");
                    currentArtist = item.optString("artist");
                    currentCover = item.optString("cover");
                    currentDuration = item.optInt("duration");
                    trackRevision++;
                    session.setMetadata(new MediaMetadata.Builder()
                            .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle)
                            .putString(MediaMetadata.METADATA_KEY_ARTIST, currentArtist)
                            .putString(MediaMetadata.METADATA_KEY_ART_URI, currentCover)
                            .putLong(MediaMetadata.METADATA_KEY_DURATION, item.getLong("duration")).build());
                    if (state == 2 && !metadata.equals(lastRecorded)) {
                        SharedPreferences prefs = getSharedPreferences("history", MODE_PRIVATE);
                        org.json.JSONArray old = new org.json.JSONArray(prefs.getString("tracks", "[]"));
                        org.json.JSONArray history = new org.json.JSONArray().put(item);
                        for (int i = 0; i < old.length() && history.length() < 100; i++) history.put(old.get(i));
                        prefs.edit().putString("tracks", history.toString()).apply();
                        lastRecorded = metadata;
                    }
                } catch (org.json.JSONException ignored) { }
            }
            if (state != lastState) {
                lastState = state;
                message = state == 2 ? "Reproduzindo Spotify" : state == 3 ? "Pausado" : "Conectando ao Spotify…";
                update(state == 2 ? PlaybackState.STATE_PLAYING : state == 3 ? PlaybackState.STATE_PAUSED : PlaybackState.STATE_BUFFERING);
            }
            handler.postDelayed(this, 300);
        }
    };
    static final String OPEN = "me.paolino.spotifast.OPEN";
    static final String PLAY = "me.paolino.spotifast.PLAY";
    static final String PAUSE = "me.paolino.spotifast.PAUSE";
    static final String STOP = "me.paolino.spotifast.STOP";
    private static final int ID = 42;
    private static final String CHANNEL = "playback";
    private MediaPlayer player;
    private MediaSession session;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private boolean ready, resume, foreground;
    private String message = "Escolha uma faixa no dispositivo.";
    private final AudioAttributes attributes = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    final class LocalBinder extends Binder {
        PlaybackService service() { return PlaybackService.this; }
    }

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { pause(false); }
    };

    @Override public void onCreate() {
        super.onCreate();
        audio = getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(change -> {
                    if (change == AudioManager.AUDIOFOCUS_GAIN && resume) play();
                    else if (change < 0) pause(change != AudioManager.AUDIOFOCUS_LOSS);
                }).build();
        session = new MediaSession(this, "Spotifast");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause(false); }
            @Override public void onStop() { finishPlayback(); }
            @Override public void onSkipToNext() { if (streaming) streamCommand(-6); }
            @Override public void onSkipToPrevious() { if (streaming) streamCommand(-7); }
            @Override public void onSeekTo(long position) {
                seek((int)Math.min(Integer.MAX_VALUE, Math.max(0, position)));
            }
        });
        session.setPlaybackToLocal(attributes);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Reprodução", NotificationManager.IMPORTANCE_LOW));
        IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(noisy, filter, RECEIVER_NOT_EXPORTED);
        else registerReceiver(noisy, filter);
    }

    @Override public IBinder onBind(Intent intent) { return new LocalBinder(); }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        String action = intent.getAction();
        if (OPEN.equals(action) && intent.getData() != null) {
            startForeground(ID, notification());
            foreground = true;
            open(intent.getData());
        } else if (STREAM.equals(action)) {
            if (streaming && changeTrack(intent.getStringExtra("track"), false) == 1) return START_NOT_STICKY;
            startForeground(ID, notification());
            foreground = true;
            resetPlayer();
            session.setActive(true);
            if (audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED &&
                    startStream(intent.getStringExtra("token"), intent.getStringExtra("track"), getCacheDir().getAbsolutePath(), deviceId()) == 1) {
                streaming = true;
                lastState = 0;
                pollStream.run();
            } else {
                finishPlayback();
                message = "Não foi possível iniciar a reprodução.";
            }
        } else if (PLAY.equals(action)) play();
        else if (PAUSE.equals(action)) pause(false);
        else if (STOP.equals(action)) finishPlayback();
        return START_NOT_STICKY;
    }

    private String deviceId() {
        SharedPreferences settings = getSharedPreferences("connect", MODE_PRIVATE);
        String value = settings.getString("device", null);
        if (value == null) {
            value = java.util.UUID.randomUUID().toString();
            settings.edit().putString("device", value).apply();
        }
        return value;
    }

    boolean enqueue(String uri) { return streaming && changeTrack(uri, true) == 1; }

    private void open(Uri uri) {
        resetPlayer();
        message = "Carregando áudio…";
        session.setActive(true);
        update(PlaybackState.STATE_BUFFERING);
        player = new MediaPlayer();
        try {
            player.setAudioAttributes(attributes);
            player.setOnPreparedListener(p -> {
                if (p == player) {
                    currentDuration = p.getDuration();
                    trackRevision++;
                    ready = true;
                    play();
                }
            });
            player.setOnCompletionListener(p -> {
                finishPlayback();
                message = "Faixa concluída";
            });
            player.setOnErrorListener((p, what, extra) -> {
                finishPlayback();
                message = "Falha ao reproduzir o áudio.";
                return true;
            });
            try (android.database.Cursor cursor = getContentResolver().query(uri,
                    new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) currentTitle = cursor.getString(0);
            } catch (RuntimeException ignored) { }
            try (android.content.res.AssetFileDescriptor fd =
                         getContentResolver().openAssetFileDescriptor(uri, "r")) {
                if (fd == null) throw new java.io.IOException();
                player.setDataSource(fd);
            }
            player.prepareAsync();
        } catch (Exception error) {
            finishPlayback();
            message = "Não foi possível abrir este áudio.";
        }
    }

    private void play() {
        if (!ready && !streaming) return;
        resume = false;
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            message = "Áudio indisponível no momento.";
            update(PlaybackState.STATE_PAUSED);
            return;
        }
        if (streaming) { streamCommand(-2); return; }
        player.start();
        message = "Reproduzindo";
        update(PlaybackState.STATE_PLAYING);
    }

    private void pause(boolean transientLoss) {
        boolean wasPlaying = playing();
        if (streaming) streamCommand(-1);
        else if (wasPlaying) player.pause();
        resume = transientLoss && (wasPlaying || resume);
        if (!transientLoss) audio.abandonAudioFocusRequest(focus);
        if (ready) {
            message = "Pausado";
            update(PlaybackState.STATE_PAUSED);
        }
    }

    private PendingIntent command(String action) {
        return PendingIntent.getService(this, 0, new Intent(this, PlaybackService.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification notification() {
        boolean playing = playing();
        PendingIntent show = PendingIntent.getActivity(this, 0, new Intent(this, PlayerActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(currentTitle.isEmpty() ? "Spotifast" : currentTitle).setContentText(message).setContentIntent(show)
                .setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(playing ? android.R.drawable.ic_media_pause :
                        android.R.drawable.ic_media_play, playing ? "Pausar" : "Reproduzir", command(playing ? PAUSE : PLAY)).build())
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_delete, "Encerrar", command(STOP)).build())
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1))
                .build();
    }

    private void update(int state) {
        session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY |
                PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SEEK_TO |
                PlaybackState.ACTION_STOP | (streaming ? PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS : 0)).setState(state, position(), playing() ? 1 : 0).build());
        if (foreground) startForeground(ID, notification());
    }

    private void resetPlayer() {
        if (streaming) streamCommand(-3);
        streaming = false;
        currentTitle = "";
        currentArtist = "";
        currentCover = "";
        currentDuration = 0;
        trackRevision++;
        currentMetadata = "";
        lastRecorded = "";
        session.setMetadata(null);
        handler.removeCallbacks(pollStream);
        ready = false;
        resume = false;
        if (player != null) player.release();
        player = null;
    }

    private void finishPlayback() {
        resetPlayer();
        audio.abandonAudioFocusRequest(focus);
        foreground = false;
        update(PlaybackState.STATE_STOPPED);
        session.setActive(false);
        message = "Escolha uma faixa no dispositivo.";
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    long trackRevision() { return trackRevision; }
    boolean active() { return foreground; }
    boolean canSkip() { return streaming; }
    String title() { return currentTitle; }
    String artist() { return currentArtist; }
    String cover() { return currentCover; }
    int duration() { return currentDuration; }

    void seek(int position) {
        if (streaming) streamCommand(Math.max(0, position));
        else if (ready) player.seekTo(Math.max(0, position), MediaPlayer.SEEK_CLOSEST);
    }

    void skip(boolean next) { if (streaming) streamCommand(next ? -6 : -7); }

    boolean ready() { return ready || streaming; }
    boolean playing() { return streaming ? streamCommand(-4) == 2 : ready && player.isPlaying(); }
    int position() { return streaming ? streamCommand(-5) : ready ? player.getCurrentPosition() : 0; }
    String status() { return currentTitle.isEmpty() ? message : currentTitle + " · " + message; }
    String message() { return message; }
    void toggle() { if (playing()) pause(false); else play(); }

    @Override public void onDestroy() {
        resetPlayer();
        audio.abandonAudioFocusRequest(focus);
        unregisterReceiver(noisy);
        session.release();
        super.onDestroy();
    }
}
