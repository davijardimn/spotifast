package me.paolino.spotifast;

import android.app.*;
import android.content.*;
import android.media.*;
import android.media.session.*;
import android.net.Uri;
import android.os.*;

/** Owns the decoder independently of the visible lyrics view. */
public final class PlaybackService extends Service {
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
            @Override public void onSeekTo(long position) {
                if (ready) player.seekTo(Math.max(0, position), MediaPlayer.SEEK_CLOSEST);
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
        } else if (PLAY.equals(action)) play();
        else if (PAUSE.equals(action)) pause(false);
        else if (STOP.equals(action)) finishPlayback();
        return START_NOT_STICKY;
    }

    private void open(Uri uri) {
        resetPlayer();
        message = "Carregando áudio…";
        session.setActive(true);
        update(PlaybackState.STATE_BUFFERING);
        player = new MediaPlayer();
        try {
            player.setAudioAttributes(attributes);
            player.setOnPreparedListener(p -> {
                if (p == player) { ready = true; play(); }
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
        if (!ready) return;
        resume = false;
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            message = "Áudio indisponível no momento.";
            update(PlaybackState.STATE_PAUSED);
            return;
        }
        player.start();
        message = "Reproduzindo";
        update(PlaybackState.STATE_PLAYING);
    }

    private void pause(boolean transientLoss) {
        boolean wasPlaying = playing();
        if (wasPlaying) player.pause();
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
                .setContentTitle("Spotifast").setContentText(message).setContentIntent(show)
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
                PlaybackState.ACTION_STOP).setState(state, position(), playing() ? 1 : 0).build());
        if (foreground) getSystemService(NotificationManager.class).notify(ID, notification());
    }

    private void resetPlayer() {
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

    boolean ready() { return ready; }
    boolean playing() { return ready && player.isPlaying(); }
    int position() { return ready ? player.getCurrentPosition() : 0; }
    String status() { return message; }
    void toggle() { if (playing()) pause(false); else play(); }

    @Override public void onDestroy() {
        resetPlayer();
        audio.abandonAudioFocusRequest(focus);
        unregisterReceiver(noisy);
        session.release();
        super.onDestroy();
    }
}
