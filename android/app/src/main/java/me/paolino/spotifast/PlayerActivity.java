package me.paolino.spotifast;

import android.app.Activity;
import android.content.*;
import android.os.IBinder;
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
    private static native String presetNames();
    private static native void setPreset(int index);
    static native String canonicalLink(String text);
    static native String parseLyrics(String text);
    private static final int AUDIO = 1, LYRICS = 2;
    private PlaybackService playback;
    private boolean bound;
    private final ServiceConnection connection = new ServiceConnection() {
        public void onServiceConnected(ComponentName name, IBinder binder) {
            playback = ((PlaybackService.LocalBinder) binder).service();
        }
        public void onServiceDisconnected(ComponentName name) { playback = null; }
    };
    private JSONArray lines;
    private int activeLine = -1;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private TextView status, words;
    private Button play;
    private LinearLayout layout;
    private final LinearLayout[] pages = new LinearLayout[3];
    private ScrollView scroll;
    private int currentPage;

    private void showPage(int selected) {
        currentPage = selected;
        for (int i = 0; i < pages.length; i++) pages[i].setVisibility(i == selected ? View.VISIBLE : View.GONE);
        scroll.scrollTo(0, 0);
    }

    private int lyricRequest;
    private SpotifyAccount account, streaming;
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private TextView results;
    private LinearLayout tracks;
    private boolean busy;

    interface Request { String run() throws Exception; }

    private void request(Request job) {
        if (busy) return;
        busy = true;
        results.setText("Carregando…");
        network.execute(() -> {
            String message;
            try { message = job.run(); }
            catch (Exception error) {
                message = error instanceof IOException ? error.getMessage() : "Não foi possível concluir a solicitação.";
            }
            String result = message;
            runOnUiThread(() -> {
                busy = false;
                if (!isDestroyed()) results.setText(result);
            });
        });
    }

    private void playTrack(String track) {
            request(() -> {
                String token = streaming.token();
                Intent open = new Intent(this, PlaybackService.class).setAction(PlaybackService.STREAM)
                        .putExtra("track", track).putExtra("token", token);
                startForegroundService(open);
                return "Faixa enviada ao player";
            });
    }

    private void browse(String query, boolean library, String type) {
        request(() -> {
            Uri.Builder path = Uri.parse("https://api.spotify.com/v1/" + (library ? "me/tracks" : "search")).buildUpon()
                    .appendQueryParameter("limit", "10");
            if (!library) path.appendQueryParameter("type", type).appendQueryParameter("q", query);
            JSONObject response = account.read(path.build());
            JSONArray items = (library ? response : response.getJSONObject(type + "s")).getJSONArray("items");
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                tracks.removeAllViews();
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    if (library && item != null) item = item.optJSONObject("track");
                    if (item == null) continue;
                    String uri = item.optString("uri");
                    Button row = new Button(this);
                    JSONArray artists = item.optJSONArray("artists");
                    String artist = artists != null && artists.optJSONObject(0) != null ?
                            artists.optJSONObject(0).optString("name") : "";
                    row.setText(artist.isEmpty() ? item.optString("name") : item.optString("name") + " · " + artist);
                    row.setAllCaps(false);
                    row.setOnClickListener(v -> playTrack(uri));
                    if (uri.startsWith("spotify:track:")) {
                        row.setOnLongClickListener(v -> {
                            results.setText(playback != null && playback.enqueue(uri) ? "Enviada à fila" : "Inicie a reprodução Spotify primeiro");
                            return true;
                        });
                    }
                    tracks.addView(row);
                }
            });
            return items.length() == 0 ? "Nenhuma faixa encontrada." : "";
        });
    }


    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        scroll = new ScrollView(this);
        layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int margin = Math.round(20 * getResources().getDisplayMetrics().density);
        layout.setPadding(margin, margin, margin, margin);
        root.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(),
                    i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            return i;
        });
        scroll.addView(layout);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout container = layout;
        for (int i = 0; i < pages.length; i++) {
            pages[i] = new LinearLayout(this);
            pages[i].setOrientation(LinearLayout.VERTICAL);
            container.addView(pages[i]);
        }
        layout = pages[0];
        setContentView(root);
        label("Spotifast", 32).setTextColor(0xff55df94);
        status = label("Escolha uma faixa no dispositivo.", 16);
        button("Abrir áudio", v -> pick(AUDIO));
        play = button("Reproduzir", v -> { if (playback != null) playback.toggle(); });
        play.setEnabled(false);
        button("Abrir letra (.lrc ou .txt)", v -> pick(LYRICS));
        words = label("", 24);
        String[] presets = presetNames().split("\n");
        int saved = getPreferences(MODE_PRIVATE).getInt("preset", 0);
        setPreset(saved);
        button("Equalizador Spotify", v -> new android.app.AlertDialog.Builder(this)
                .setTitle("Equalizador").setSingleChoiceItems(presets, getPreferences(MODE_PRIVATE).getInt("preset", 0),
                        (dialog, index) -> {
                            setPreset(index);
                            getPreferences(MODE_PRIVATE).edit().putInt("preset", index).apply();
                            dialog.dismiss();
                        }).show());
        account = new SpotifyAccount(this, false);
        streaming = new SpotifyAccount(this, true);
        layout = pages[2];
        label("Conta Spotify", 24);
        EditText client = new EditText(this);
        client.setSingleLine();
        client.setHint("Client ID do seu app Spotify");
        layout.addView(client);
        label("URI de redirecionamento: " + SpotifyAccount.REDIRECT, 14);
        button("Entrar no Spotify", v -> {
            String id = client.getText().toString().trim();
            request(() -> {
                account.login(id, uri -> startActivity(new Intent(Intent.ACTION_VIEW, uri)));
                return "Sessão iniciada";
            });
        });
        button("Autorizar reprodução Spotify", v -> request(() -> {
            streaming.login(SpotifyAccount.PLAYBACK_CLIENT, uri -> startActivity(new Intent(Intent.ACTION_VIEW, uri)));
            return "Reprodução autorizada";
        }));
        layout = pages[1];
        label("Biblioteca e pesquisa", 24);
        EditText address = new EditText(this);
        address.setSingleLine();
        address.setHint("Link ou URI de uma faixa Spotify");
        layout.addView(address);
        button("Reproduzir faixa Spotify", v -> {
            String track = canonicalLink(address.getText().toString());
            if (track == null || !track.startsWith("spotify:track:")) {
                results.setText("Escolha um link de faixa Spotify.");
                return;
            }
            playTrack(track);
        });
        EditText query = new EditText(this);
        query.setHint("Nome da faixa");
        query.setSingleLine();
        layout.addView(query);
        String[] kinds = {"track", "artist", "album", "playlist"};
        Spinner category = new Spinner(this);
        category.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new String[]{"Faixas", "Artistas", "Álbuns", "Playlists"}));
        layout.addView(category);
        button("Pesquisar", v -> browse(query.getText().toString(), false, kinds[category.getSelectedItemPosition()]));
        button("Histórico", v -> {
            tracks.removeAllViews();
            try {
                JSONArray recent = new JSONArray(getSharedPreferences("history", MODE_PRIVATE).getString("tracks", "[]"));
                results.setText(recent.length() == 0 ? "Histórico vazio" : "Histórico");
                for (int i = 0; i < recent.length(); i++) {
                    JSONObject item = recent.getJSONObject(i);
                    Button row = new Button(this);
                    row.setText(item.getString("name"));
                    String uri = item.getString("uri");
                    row.setOnClickListener(view -> playTrack(uri));
                    tracks.addView(row);
                }
            } catch (JSONException error) { results.setText("Histórico indisponível"); }
        });
        button("Faixas curtidas", v -> browse("", true, "track"));
        layout = pages[2];
        button("Sair do Spotify", v -> request(() -> {
            startService(new Intent(this, PlaybackService.class).setAction(PlaybackService.STOP));
            streaming.logout();
            account.logout();
            getSharedPreferences("history", MODE_PRIVATE).edit().clear().apply();
            return "Sessão encerrada";
        }));
        layout = container;
        results = label("", 16);
        layout = pages[1];
        tracks = new LinearLayout(this);
        tracks.setOrientation(LinearLayout.VERTICAL);
        layout.addView(tracks);
        LinearLayout tabs = new LinearLayout(this);
        String[] labels = {"Player", "Explorar", "Conta"};
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            Button tab = new Button(this);
            tab.setText(labels[i]);
            tab.setAllCaps(false);
            tab.setOnClickListener(v -> showPage(index));
            tabs.addView(tab, new LinearLayout.LayoutParams(0, -2, 1));
        }
        root.addView(tabs);
        showPage(state == null ? 0 : state.getInt("page", 0));

    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("page", currentPage);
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
        Intent open = new Intent(this, PlaybackService.class).setAction(PlaybackService.OPEN).setData(uri);
        startForegroundService(open);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (playback == null) { main.postDelayed(this, 300); return; }
            play.setEnabled(playback.ready());
            play.setText(playback.playing() ? "Pausar" : "Reproduzir");
            if (!status.getText().toString().equals(playback.status())) status.setText(playback.status());
            if (lines != null) {
                int position = playback.position();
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
            main.postDelayed(this, playback.playing() ? 150 : 750);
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

    @Override protected void onStart() {
        super.onStart();
        bound = bindService(new Intent(this, PlaybackService.class), connection, BIND_AUTO_CREATE);
        main.post(tick);
    }

    @Override protected void onStop() {
        main.removeCallbacks(tick);
        if (bound) unbindService(connection);
        bound = false;
        playback = null;
        super.onStop();
    }

    @Override protected void onDestroy() {
        files.shutdownNow();
        network.shutdownNow();
        super.onDestroy();
    }
}
