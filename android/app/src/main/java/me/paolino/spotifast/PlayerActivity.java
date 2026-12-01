package me.paolino.spotifast;

import android.app.Activity;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Local track playback with Spotifast's shared timed lyrics parser. */
public final class PlayerActivity extends Activity {
    static { System.loadLibrary("spotifast_android"); }
    private static native String parseLyrics(String text);
    private static final int AUDIO = 1, LYRICS = 2;
    private MediaPlayer player;
    private boolean ready;
    private JSONArray lines;
    private int activeLine = -1;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private TextView status, words;
    private Button play;
    private LinearLayout layout;
    private int lyricRequest;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int margin = Math.round(20 * getResources().getDisplayMetrics().density);
        layout.setPadding(margin, margin, margin, margin);
        scroll.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(),
                    i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            return i;
        });
        scroll.addView(layout);
        setContentView(scroll);
        label("Spotifast", 32).setTextColor(0xff55df94);
        status = label("Escolha uma faixa no dispositivo.", 16);
        button("Abrir áudio", v -> pick(AUDIO));
        play = button("Reproduzir", v -> toggle());
        play.setEnabled(false);
        button("Abrir letra (.lrc ou .txt)", v -> pick(LYRICS));
        words = label("", 24);
    }

    private TextView label(String text, int size) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        layout.addView(view);
        return view;
    }

    private Button button(String text, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(text);
        button.setOnClickListener(listener);
        layout.addView(button);
        return button;
    }

    private void pick(int kind) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(kind == AUDIO ? "audio/*" : "*/*");
        startActivityForResult(intent, kind);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (code == AUDIO) openAudio(uri);
        if (code == LYRICS) openLyrics(uri);
    }

    private void openAudio(Uri uri) {
        releasePlayer();
        status.setText("Carregando áudio…");
        player = new MediaPlayer();
        try {
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            player.setOnPreparedListener(p -> {
                if (p != player) return;
                ready = true;
                play.setEnabled(true);
                status.setText("Faixa pronta");
            });
            player.setOnCompletionListener(p -> {
                p.seekTo(0);
                play.setText("Reproduzir");
                main.removeCallbacks(tick);
            });
            player.setOnErrorListener((p, what, extra) -> {
                releasePlayer();
                status.setText("Falha ao reproduzir o áudio.");
                return true;
            });
            player.setDataSource(this, uri);
            player.prepareAsync();
        } catch (IOException | RuntimeException error) {
            releasePlayer();
            status.setText("Não foi possível abrir este áudio.");
        }
    }

    private void toggle() {
        if (!ready) return;
        if (player.isPlaying()) {
            player.pause();
            play.setText("Reproduzir");
            main.removeCallbacks(tick);
        } else {
            player.start();
            play.setText("Pausar");
            main.removeCallbacks(tick);
            tick.run();
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!ready || !player.isPlaying()) return;
            if (lines != null) {
                int position = player.getCurrentPosition();
                int lo = 0, hi = lines.length();
                while (lo < hi) {
                    int mid = lo + (hi - lo) / 2;
                    if (lines.optJSONObject(mid).optLong("at_ms") <= position) lo = mid + 1;
                    else hi = mid;
                }
                if (activeLine != lo - 1) {
                    activeLine = lo - 1;
                    words.setText(lo == 0 ? "" : lines.optJSONObject(activeLine).optString("text"));
                }
            }
            main.postDelayed(this, 150);
        }
    };

    private void openLyrics(Uri uri) {
        int request = ++lyricRequest;
        files.execute(() -> {
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException();
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] block = new byte[8192];
                int count;
                while ((count = input.read(block)) != -1) {
                    if (bytes.size() + count > 1024 * 1024) throw new IOException();
                    bytes.write(block, 0, count);
                }
                JSONObject lyrics = new JSONObject(parseLyrics(bytes.toString(StandardCharsets.UTF_8.name())));
                JSONArray parsed = lyrics.getJSONArray("lines");
                boolean timed = lyrics.getBoolean("synced");
                StringBuilder text = new StringBuilder();
                if (!timed) for (int i = 0; i < parsed.length(); i++)
                    text.append(parsed.getJSONObject(i).getString("text")).append('\n');
                runOnUiThread(() -> {
                    if (request != lyricRequest || isDestroyed()) return;
                    activeLine = -2;
                    lines = timed ? parsed : null;
                    words.setText(timed ? "Letra sincronizada carregada" : text.toString());
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!isDestroyed() && request == lyricRequest)
                        status.setText("Não foi possível ler a letra (limite de 1 MiB).");
                });
            }
        });
    }

    private void releasePlayer() {
        main.removeCallbacks(tick);
        ready = false;
        play.setEnabled(false);
        play.setText("Reproduzir");
        if (player != null) player.release();
        player = null;
    }

    @Override protected void onStop() {
        if (ready && player.isPlaying()) toggle();
        super.onStop();
    }

    @Override protected void onDestroy() {
        releasePlayer();
        files.shutdownNow();
        super.onDestroy();
    }
}
