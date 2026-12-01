package me.paolino.spotifast;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.*;
import android.text.TextUtils;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.*;

/** Presents the Spotify catalog and the bound Android playback session. */
public final class PlayerActivity extends Activity {
    static { System.loadLibrary("spotifast_android"); }
    private static native String presetNames();
    private static native void setPreset(int index);
    static native String canonicalLink(String text);
    static native String parseLyrics(String text);

    private static final int BG = 0xff101214, PANEL = 0xff191d20, CARD = 0xff22272c,
            INK = 0xfff5f6f7, MUTED = 0xffadb6bf, GREEN = 0xff5ee7a0, DARK = 0xff0c2117;
    private static final int AUDIO = 1, LYRICS = 2, SETTINGS = 3, NOW_PLAYING = 4, DETAIL = 5;
    private static final String[] TAB_LABELS = {"Início", "Buscar", "Biblioteca"};
    private static final String[] TAB_ICONS = {"home", "search", "library"};

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService network = Executors.newFixedThreadPool(3);
    private final ExecutorService actions = Executors.newSingleThreadExecutor();
    private final CoverArt artwork = new CoverArt();
    private final LinearLayout[] pages = new LinearLayout[3];
    private final LinearLayout[] tabs = new LinearLayout[3];
    private final boolean[] populated = new boolean[3];
    private final int[] scrollPositions = new int[3];
    private LinearLayout root, header, bottom, mini;
    private ScrollView scroll;
    private TextView miniTitle, miniSubtitle, banner;
    private ImageButton miniPlay, bigPlay, previous, next;
    private ImageView miniArt, bigArt;
    private TextView bigTitle, bigArtist, elapsed, total, words;
    private SeekBar progress;
    private boolean seeking;
    private int screen, tab, libraryFilter, searchFilter;
    private String query = "";
    private Catalog.Item detailItem;
    private boolean busy, bound, visible;
    private PlaybackService playback;
    private SpotifyAccount account, streaming;
    private JSONArray lyrics;
    private String plainLyrics = "";
    private int lyricRequest;
    private long shownRevision = -1;
    private String lastStatus = "";
    private Boolean previousPlaying;
    private boolean authPending;
    private String authorizedTrack;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            playback = ((PlaybackService.LocalBinder) binder).service();
            shownRevision = -1;
            previousPlaying = null;
            refreshPlayer();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            playback = null;
            mini.setVisibility(View.GONE);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        account = new SpotifyAccount(this, false);
        streaming = new SpotifyAccount(this, true);
        setPreset(getPreferences(MODE_PRIVATE).getInt("preset", 0));
        root = column();
        root.setBackgroundColor(BG);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            }
            return insets;
        });
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        header = row();
        header.setPadding(dp(20), dp(4), dp(14), dp(4));
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));
        banner = text("", 14, MUTED);
        banner.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        banner.setPadding(dp(20), dp(6), dp(20), dp(8));
        banner.setVisibility(View.GONE);
        root.addView(banner);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        createMiniPlayer();
        createNavigation();
        setContentView(root);
        tab = state == null ? 0 : state.getInt("tab", 0);
        show(tab);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("tab", tab);
    }

    private void createNavigation() {
        bottom = row();
        bottom.setBackgroundColor(PANEL);
        for (int i = 0; i < tabs.length; i++) {
            int selected = i;
            LinearLayout entry = column();
            entry.setGravity(Gravity.CENTER);
            entry.setPadding(dp(4), dp(8), dp(4), dp(8));
            entry.setMinimumHeight(dp(64));
            entry.setContentDescription(TAB_LABELS[i]);
            entry.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            entry.setOnClickListener(view -> show(selected));
            tabs[i] = entry;
            bottom.addView(entry, new LinearLayout.LayoutParams(0, -1, 1));
        }
        root.addView(bottom, new LinearLayout.LayoutParams(-1, -2));
    }

    private void markTab() {
        for (int i = 0; i < tabs.length; i++) {
            boolean selected = i == tab;
            LinearLayout entry = tabs[i];
            entry.setSelected(selected);
            entry.setBackground(ripple(PANEL, 0));
            entry.removeAllViews();
            ImageView icon = new ImageView(this);
            icon.setImageDrawable(new UiIcon(TAB_ICONS[i], selected ? GREEN : MUTED));
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            entry.addView(icon, new LinearLayout.LayoutParams(dp(23), dp(23)));
            TextView name = text(TAB_LABELS[i], 12, selected ? GREEN : MUTED);
            name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            entry.addView(name);
        }
    }

    private void show(int target) {
        if (screen < 3) scrollPositions[tab] = scroll.getScrollY();
        screen = target;
        if (target < 3) tab = target;
        scroll.removeAllViews();
        header.removeAllViews();
        bottom.setVisibility(target == NOW_PLAYING ? View.GONE : View.VISIBLE);
        shownRevision = -1;
        previousPlaying = null;
        if (target < 3) {
            if (pages[tab] == null) pages[tab] = body();
            scroll.addView(pages[tab]);
            if (!populated[tab]) {
                populated[tab] = true;
                renderTab(tab);
            }
            int restore = scrollPositions[tab];
            scroll.post(() -> scroll.scrollTo(0, restore));
            toolbar(tab == 0 ? "Spotifast" : TAB_LABELS[tab], null);
            markTab();
        } else {
            LinearLayout page = body();
            scroll.addView(page);
            if (target == SETTINGS) {
                toolbar("Configurações", "back");
                settings(page);
            } else if (target == DETAIL) {
                toolbar(detailItem.type.equals("artist") ? "Artista" : "Coleção", "back");
                detail(page, detailItem);
            } else {
                toolbar("Reprodução", "down");
                expandedPlayer(page);
            }
            scroll.scrollTo(0, 0);
        }
        refreshPlayer();
    }

    private void toolbar(String title, String back) {
        if (back != null) header.addView(iconButton(back, "Voltar", MUTED, BG, 44, () -> show(tab)));
        else if (tab == 0) {
            ImageView brand = new ImageView(this);
            brand.setImageDrawable(new UiIcon("wave", GREEN));
            brand.setPadding(dp(8), dp(8), dp(8), dp(8));
            brand.setBackground(shape(0xff19372a, 12));
            header.addView(brand, new LinearLayout.LayoutParams(dp(38), dp(38)));
            spacer(header, 10, true);
        }
        TextView name = heading(title, 22);
        header.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        if (back == null)
            header.addView(iconButton("settings", "Configurações", MUTED, PANEL, 44, () -> show(SETTINGS)));
    }

    private void renderTab(int index) {
        LinearLayout page = pages[index];
        page.removeAllViews();
        if (!account.connected()) {
            if (index == 0) welcome(page);
            else {
                section(page, index == 1 ? "Descubra música" : "Sua coleção", 32);
                note(page, "Conecte sua conta Spotify para " + (index == 1 ? "pesquisar no catálogo." : "ver suas músicas salvas."));
                page.addView(button("Conectar Spotify", true, this::connectCatalog));
            }
            return;
        }
        switch (index) {
            case 0: home(page); break;
            case 1: search(page); break;
            default: library(page); break;
        }
    }

    private void welcome(LinearLayout page) {
        LinearLayout hero = column();
        hero.setPadding(dp(24), dp(28), dp(24), dp(26));
        GradientDrawable gradient = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff214436, 0xff192426, PANEL});
        gradient.setCornerRadius(dp(26));
        hero.setBackground(gradient);
        ImageView mark = new ImageView(this);
        mark.setImageDrawable(new UiIcon("wave", GREEN));
        mark.setBackground(shape(0xff27503d, 18));
        mark.setPadding(dp(14), dp(14), dp(14), dp(14));
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        hero.addView(mark, new LinearLayout.LayoutParams(dp(62), dp(62)));
        spacer(hero, 22, false);
        hero.addView(heading("Sua música,\nmais perto.", 38));
        note(hero, "Explore o catálogo e ouça a sua biblioteca do Spotify.");
        hero.addView(button("Conectar Spotify", true, this::connectCatalog));
        page.addView(hero);
        spacer(page, 20, false);
        page.addView(button("Ouvir arquivos do dispositivo", false, () -> show(SETTINGS)));
    }

    private void home(LinearLayout page) {
        TextView greeting = heading("Sua música", 34);
        page.addView(greeting);
        fetch(Catalog.API + "me", data -> {
            String name = data.optString("display_name", "");
            if (!name.isEmpty() && !"null".equals(name)) greeting.setText("Olá, " + name);
        }, error -> { });
        spacer(page, 12, false);
        page.addView(button("Faixas curtidas", false, () -> { libraryFilter = 0; openLibrary(); }));
        section(page, "Tocadas recentemente", 24);
        LinearLayout recent = column();
        page.addView(recent);
        load(recent, Catalog.RECENT, null, true, true);
        section(page, "Suas playlists", 24);
        LinearLayout playlists = column();
        page.addView(playlists);
        load(playlists, Catalog.PLAYLISTS, null, true, false);
    }

    private void openLibrary() {
        populated[2] = false;
        show(2);
    }

    private void library(LinearLayout page) {
        section(page, "Sua biblioteca", 32);
        LinearLayout filters = row();
        page.addView(filters);
        LinearLayout list = column();
        page.addView(list);
        String[] labels = {"Curtidas", "Álbuns", "Playlists"};
        String[] endpoints = {Catalog.LIKED, Catalog.ALBUMS, Catalog.PLAYLISTS};
        filterLibrary(filters, list, endpoints, labels);
    }

    private void filterLibrary(LinearLayout filters, LinearLayout list, String[] endpoints, String[] labels) {
        filters.removeAllViews();
        for (int i = 0; i < labels.length; i++) {
            int filter = i;
            chip(filters, labels[i], i == libraryFilter, () -> {
                libraryFilter = filter;
                filterLibrary(filters, list, endpoints, labels);
            });
        }
        list.removeAllViews();
        load(list, endpoints[libraryFilter], null, false, false);
    }

    private void search(LinearLayout page) {
        section(page, "Buscar", 32);
        EditText input = field("Faixa, artista, álbum ou playlist");
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setText(query);
        page.addView(input, new LinearLayout.LayoutParams(-1, -2));
        HorizontalScrollView strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        LinearLayout filters = row();
        strip.addView(filters);
        page.addView(strip);
        LinearLayout list = column();
        page.addView(list);
        String[] types = {"track", "artist", "album", "playlist"};
        String[] labels = {"Faixas", "Artistas", "Álbuns", "Playlists"};
        Runnable submit = () -> {
            query = input.getText().toString().trim();
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(), 0);
            input.clearFocus();
            searchResults(list, types);
        };
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH && (event == null || event.getKeyCode() != KeyEvent.KEYCODE_ENTER))
                return false;
            if (event == null || event.getAction() == KeyEvent.ACTION_DOWN) submit.run();
            return true;
        });
        searchChips(filters, labels, () -> {
            query = input.getText().toString().trim();
            searchResults(list, types);
        });
        searchResults(list, types);
    }

    private void searchChips(LinearLayout filters, String[] labels, Runnable changed) {
        filters.removeAllViews();
        for (int i = 0; i < labels.length; i++) {
            int filter = i;
            chip(filters, labels[i], i == searchFilter, () -> {
                searchFilter = filter;
                searchChips(filters, labels, changed);
                changed.run();
            });
        }
    }

    private void searchResults(LinearLayout list, String[] types) {
        list.removeAllViews();
        if (query.isEmpty()) {
            note(list, "Digite um nome e toque em Buscar no teclado.");
            return;
        }
        String type = types[searchFilter];
        load(list, Catalog.search(query, type), type + "s", false, false);
    }

    private void detail(LinearLayout page, Catalog.Item item) {
        ImageView cover = cover(item.type.equals("artist") ? 95 : 20);
        page.addView(cover, new LinearLayout.LayoutParams(dp(190), dp(190)));
        artwork.bind(cover, item.artwork, dp(240));
        section(page, item.name, 32);
        if (!item.subtitle.isEmpty()) note(page, item.subtitle);
        page.addView(button("Reproduzir", true, () -> play(item.uri)));
        String id = item.uri.substring(item.uri.lastIndexOf(':') + 1);
        if (!id.matches("[A-Za-z0-9]+") || !item.type.matches("artist|album|playlist")) return;
        page.addView(button("Ver no Spotify", false,
                () -> openBrowser(Uri.parse("https://open.spotify.com/" + item.type + "/" + id))));
        section(page, item.type.equals("artist") ? "Álbuns" : "Faixas", 24);
        switch (item.type) {
            case "artist": load(page, Catalog.API + "artists/" + id + "/albums?limit=10", null, false, false); break;
            case "album": load(page, Catalog.API + "albums/" + id + "/tracks?limit=20", null, false, false); break;
            case "playlist": load(page, Catalog.API + "playlists/" + id + "/items?limit=20", null, false, false); break;
        }
    }

    private void load(LinearLayout parent, String endpoint, String key, boolean shelf, boolean recent) {
        LinearLayout batch = column();
        parent.addView(batch);
        note(batch, "Carregando…");
        fetch(endpoint, data -> {
            if (batch.getParent() != parent) return;
            batch.removeAllViews();
            JSONObject payload = key == null ? data : data.optJSONObject(key);
            if (payload == null) { note(batch, "O Spotify não retornou esta coleção."); return; }
            Catalog.Page page = new Catalog.Page(payload);
            if (page.items.isEmpty()) note(batch, recent ? "Nenhuma faixa recente." : "Nenhum item encontrado.");
            if (shelf && !page.items.isEmpty()) {
                HorizontalScrollView strip = new HorizontalScrollView(this);
                strip.setHorizontalScrollBarEnabled(false);
                LinearLayout items = row();
                strip.addView(items);
                batch.addView(strip);
                for (Catalog.Item item : page.items) tile(items, item, true);
            } else for (Catalog.Item item : page.items) tile(batch, item, false);
            if (!shelf && page.next.startsWith(Catalog.API)) {
                Button more = button("Carregar mais", false, () -> { });
                more.setOnClickListener(view -> {
                    batch.removeView(more);
                    load(parent, page.next, key, false, recent);
                });
                batch.addView(more);
            }
        }, error -> {
            if (batch.getParent() != parent) return;
            batch.removeAllViews();
            note(batch, error);
            batch.addView(button("Tentar novamente", false, () -> {
                parent.removeView(batch);
                load(parent, endpoint, key, shelf, recent);
            }));
        });
    }

    private void tile(LinearLayout parent, Catalog.Item item, boolean square) {
        LinearLayout cell = square ? column() : row();
        int size = square ? 132 : 54;
        cell.setPadding(dp(square ? 10 : 8), dp(8), dp(square ? 10 : 8), dp(8));
        cell.setBackground(ripple(square ? PANEL : BG, 14));
        if (square) {
            LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(dp(152), -2);
            space.setMarginEnd(dp(10));
            parent.addView(cell, space);
        } else parent.addView(cell, new LinearLayout.LayoutParams(-1, -2));
        ImageView image = cover(item.type.equals("artist") ? size / 2 : 9);
        cell.addView(image, new LinearLayout.LayoutParams(dp(size), dp(size)));
        artwork.bind(image, item.artwork, dp(size));
        LinearLayout info = column();
        info.setPadding(dp(square ? 0 : 10), dp(square ? 8 : 0), dp(6), 0);
        TextView name = heading(item.name, 16);
        name.setMaxLines(square ? 2 : 1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(name);
        if (!item.subtitle.isEmpty()) {
            TextView sub = text(item.subtitle, 13, MUTED);
            sub.setSingleLine();
            sub.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(sub);
        }
        cell.addView(info, new LinearLayout.LayoutParams(square ? -1 : 0, -2, square ? 0 : 1));
        if (!square && item.type.equals("track")) {
            cell.addView(iconButton("play", "Reproduzir " + item.name, GREEN, PANEL, 44, () -> play(item.uri)));
        }
        cell.setFocusable(true);
        cell.setOnClickListener(view -> {
            if (item.type.equals("track")) play(item.uri);
            else { detailItem = item; show(DETAIL); }
        });
        if (item.type.equals("track")) cell.setOnLongClickListener(view -> {
            if (playback != null && playback.enqueue(item.uri)) announce("Faixa enviada à fila");
            else announce("Inicie a reprodução do Spotify para adicionar à fila.");
            return true;
        });
    }

    private void connectCatalog() {
        LinearLayout fields = column();
        fields.setPadding(dp(24), dp(4), dp(24), 0);
        note(fields, "Use um app pessoal do Spotify Developer com este endereço de retorno:");
        TextView redirect = text(SpotifyAccount.REDIRECT, 15, GREEN);
        redirect.setTextIsSelectable(true);
        fields.addView(redirect);
        EditText id = field("Client ID");
        id.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        fields.addView(id);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Conectar ao Spotify")
                .setView(fields).setNegativeButton("Cancelar", null)
                .setNeutralButton("Painel Spotify", (d, w) -> openBrowser(Uri.parse("https://developer.spotify.com/dashboard")))
                .setPositiveButton("Continuar", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = id.getText().toString().trim();
            if (!value.matches("[0-9a-fA-F]{32}")) {
                id.setError("Informe o Client ID de 32 caracteres.");
                return;
            }
            dialog.dismiss();
            authorize(account, value, this::catalogConnected);
        });
        if (account.connected()) actions.execute(() -> {
            try {
                String value = account.clientId();
                main.post(() -> { if (dialog.isShowing() && id.length() == 0) id.setText(value); });
            } catch (Exception ignored) { }
        });
    }

    private void authorize(SpotifyAccount grant, String id, Runnable completion) {
        if (authPending) {
            announce("Já há uma autorização em andamento no navegador.");
            return;
        }
        authPending = true;
        announce("Conclua a autorização no navegador e volte ao Spotifast.");
        actions.execute(() -> {
            try {
                grant.login(id, address -> {
                    FutureTask<Void> open = new FutureTask<>(() -> {
                        if (isDestroyed()) throw new IOException("Tela encerrada.");
                        startActivity(new Intent(Intent.ACTION_VIEW, address));
                        return null;
                    });
                    main.post(open);
                    try { open.get(10, TimeUnit.SECONDS); }
                    catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        open.cancel(false);
                        throw new IllegalStateException(error);
                    } catch (ExecutionException | TimeoutException error) {
                        open.cancel(false);
                        throw new IllegalStateException("Nenhum navegador disponível.", error);
                    }
                });
                main.post(() -> {
                    authPending = false;
                    if (!isDestroyed()) completion.run();
                });
            } catch (Exception error) {
                main.post(() -> {
                    authPending = false;
                    if (!isDestroyed()) announce(explain(error));
                });
            }
        });
    }

    private void catalogConnected() {
        invalidateCatalog();
        announce("Conta conectada");
        show(screen == SETTINGS ? SETTINGS : tab);
    }

    private void invalidateCatalog() {
        for (int i = 0; i < pages.length; i++) {
            populated[i] = false;
            scrollPositions[i] = 0;
            if (pages[i] != null) pages[i].removeAllViews();
        }
    }

    private void play(String uri) {
        String canonical = canonicalLink(uri);
        if (canonical == null || canonical.startsWith("spotify:search:")) {
            announce("Link do Spotify inválido.");
            return;
        }
        if (!streaming.connected()) {
            new AlertDialog.Builder(this).setTitle("Ativar reprodução")
                    .setMessage("Autorize a reprodução uma vez no navegador. Ouvir o catálogo neste dispositivo exige Spotify Premium.")
                    .setNegativeButton("Agora não", null)
                    .setPositiveButton("Autorizar", (d, w) -> authorize(streaming, SpotifyAccount.PLAYBACK_CLIENT,
                            () -> {
                                if (visible) startTrack(canonical);
                                else {
                                    authorizedTrack = canonical;
                                    announce("Reprodução ativada. Volte ao Spotifast para ouvir.");
                                }
                            })).show();
        } else startTrack(canonical);
    }

    private void startTrack(String uri) {
        if (busy) return;
        busy = true;
        actions.execute(() -> {
            try {
                String token = streaming.token();
                main.post(() -> {
                    busy = false;
                    if (!visible || isDestroyed()) return;
                    try {
                        startForegroundService(new Intent(this, PlaybackService.class).setAction(PlaybackService.STREAM)
                                .putExtra("track", uri).putExtra("token", token));
                        announce("");
                    } catch (IllegalStateException error) { announce("Abra o app para iniciar a reprodução."); }
                });
            } catch (Exception error) {
                main.post(() -> { busy = false; if (!isDestroyed()) announce(explain(error)); });
            }
        });
    }

    private void settings(LinearLayout page) {
        section(page, "Conta Spotify", 25);
        note(page, account.connected() ? "Catálogo conectado" : "Conecte o catálogo com seu Client ID.");
        page.addView(button(account.connected() ? "Reconectar catálogo" : "Conectar Spotify", true, this::connectCatalog));
        page.addView(button(streaming.connected() ? "Renovar autorização de reprodução" : "Ativar reprodução", false,
                () -> authorize(streaming, SpotifyAccount.PLAYBACK_CLIENT, () -> {
                    announce("Reprodução autorizada");
                    if (screen == SETTINGS) show(SETTINGS);
                })));
        if (account.connected() || streaming.connected()) {
            page.addView(button("Sair do Spotify", false, () -> {
                if (busy || authPending) { announce("Aguarde a solicitação atual."); return; }
                startService(new Intent(this, PlaybackService.class).setAction(PlaybackService.STOP));
                streaming.logout();
                account.logout();
                getSharedPreferences("history", MODE_PRIVATE).edit().clear().apply();
                invalidateCatalog();
                announce("");
                show(0);
            }));
        }
        section(page, "No dispositivo", 25);
        page.addView(button("Abrir áudio", false, () -> pick(AUDIO)));
        page.addView(button("Importar letra (.lrc ou .txt)", false, () -> pick(LYRICS)));
        page.addView(button("Equalizador", false, () -> new AlertDialog.Builder(this)
                .setTitle("Equalizador Spotify")
                .setSingleChoiceItems(presetNames().split("\n"), getPreferences(MODE_PRIVATE).getInt("preset", 0),
                        (dialog, index) -> {
                            setPreset(index);
                            getPreferences(MODE_PRIVATE).edit().putInt("preset", index).apply();
                            dialog.dismiss();
                        }).show()));
        section(page, "Histórico neste dispositivo", 22);
        try {
            JSONArray history = new JSONArray(getSharedPreferences("history", MODE_PRIVATE).getString("tracks", "[]"));
            if (history.length() == 0) note(page, "Nenhuma faixa reproduzida neste dispositivo.");
            else {
                LinearLayout entries = column();
                page.addView(entries);
                for (int i = 0; i < history.length(); i++) {
                    JSONObject item = history.optJSONObject(i);
                    if (item != null) tile(entries, new Catalog.Item(item, "track"), false);
                }
            }
        } catch (JSONException error) { note(page, "Histórico indisponível."); }
        section(page, "Abrir link do Spotify", 22);
        EditText link = field("Cole o link da faixa, álbum ou playlist");
        page.addView(link);
        page.addView(button("Reproduzir link", false, () -> play(link.getText().toString())));
    }

    private void createMiniPlayer() {
        mini = row();
        mini.setPadding(dp(10), dp(6), dp(8), dp(6));
        mini.setBackground(ripple(CARD, 16));
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(-1, -2);
        box.setMargins(dp(10), dp(4), dp(10), dp(6));
        root.addView(mini, box);
        miniArt = cover(8);
        mini.addView(miniArt, new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout details = column();
        details.setPadding(dp(8), 0, dp(8), 0);
        miniTitle = heading("", 15);
        miniTitle.setSingleLine();
        miniTitle.setEllipsize(TextUtils.TruncateAt.END);
        miniSubtitle = text("", 12, MUTED);
        miniSubtitle.setSingleLine();
        miniSubtitle.setEllipsize(TextUtils.TruncateAt.END);
        details.addView(miniTitle);
        details.addView(miniSubtitle);
        mini.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
        miniPlay = iconButton("play", "Reproduzir", INK, CARD, 46, this::togglePlayer);
        mini.addView(miniPlay);
        mini.setOnClickListener(view -> show(NOW_PLAYING));
        mini.setVisibility(View.GONE);
    }

    private void expandedPlayer(LinearLayout page) {
        int size = Math.min(430, Math.max(140, getResources().getConfiguration().screenWidthDp - 44));
        bigArt = cover(18);
        LinearLayout.LayoutParams artworkBox = new LinearLayout.LayoutParams(dp(size), dp(size));
        artworkBox.gravity = Gravity.CENTER_HORIZONTAL;
        artworkBox.topMargin = dp(8);
        artworkBox.bottomMargin = dp(22);
        page.addView(bigArt, artworkBox);
        bigTitle = heading("", 30);
        page.addView(bigTitle);
        bigArtist = text("", 16, MUTED);
        page.addView(bigArtist);
        spacer(page, 16, false);
        progress = new SeekBar(this);
        progress.setContentDescription("Posição da faixa");
        progress.setProgressTintList(ColorStateList.valueOf(GREEN));
        progress.setThumbTintList(ColorStateList.valueOf(GREEN));
        progress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) { seeking = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                if (playback != null) playback.seek(bar.getProgress());
                seeking = false;
            }
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (user) {
                    elapsed.setText(time(value));
                    if (!seeking && playback != null) playback.seek(value);
                }
            }
        });
        page.addView(progress);
        LinearLayout times = row();
        elapsed = text("0:00", 12, MUTED);
        total = text("0:00", 12, MUTED);
        times.addView(elapsed, new LinearLayout.LayoutParams(0, -2, 1));
        times.addView(total);
        page.addView(times);
        spacer(page, 12, false);
        LinearLayout transport = row();
        transport.setGravity(Gravity.CENTER);
        previous = iconButton("previous", "Faixa anterior", INK, BG, 56, () -> skip(false));
        next = iconButton("next", "Próxima faixa", INK, BG, 56, () -> skip(true));
        bigPlay = iconButton("play", "Reproduzir", DARK, GREEN, 72, this::togglePlayer);
        transport.addView(previous);
        spacer(transport, 12, true);
        transport.addView(bigPlay);
        spacer(transport, 12, true);
        transport.addView(next);
        page.addView(transport);
        words = text("", 22, MUTED);
        words.setPadding(0, dp(20), 0, 0);
        page.addView(words);
    }

    private void refreshPlayer() {
        if (playback == null) return;
        boolean active = playback.active();
        mini.setVisibility(active && screen != NOW_PLAYING ? View.VISIBLE : View.GONE);
        boolean playing = playback.playing();
        if (previousPlaying == null || playing != previousPlaying) {
            previousPlaying = playing;
            setPlayIcon(miniPlay, playing, INK);
            if (screen == NOW_PLAYING) setPlayIcon(bigPlay, playing, DARK);
        }
        miniPlay.setEnabled(playback.ready());
        if (shownRevision != playback.trackRevision()) {
            shownRevision = playback.trackRevision();
            String title = playback.title();
            if (title == null || title.isEmpty()) title = active ? "Carregando faixa…" : "Reprodução encerrada";
            miniTitle.setText(title);
            miniSubtitle.setText(playback.artist());
            artwork.bind(miniArt, playback.cover(), dp(56));
            if (screen == NOW_PLAYING) {
                bigTitle.setText(title);
                bigArtist.setText(playback.artist());
                artwork.bind(bigArt, playback.cover(), dp(430));
            }
        }
        String state = playback.message();
        if (!state.equals(lastStatus)) {
            lastStatus = state;
            if (!active && !state.equals("Escolha uma faixa no dispositivo.")) announce(state);
        }
        if (screen == NOW_PLAYING) {
            int position = playback.position();
            int duration = playback.duration();
            bigPlay.setEnabled(playback.ready());
            previous.setEnabled(playback.canSkip());
            next.setEnabled(playback.canSkip());
            progress.setEnabled(playback.ready() && duration > 0);
            if (!seeking) {
                progress.setMax(Math.max(1, duration));
                progress.setProgress(position);
                elapsed.setText(time(position));
            }
            total.setText(time(duration));
            String line = lyricAt(position);
            if (!TextUtils.equals(words.getText(), line)) words.setText(line);
        }
    }

    private static String time(int millis) {
        int seconds = Math.max(0, millis / 1000);
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    private void togglePlayer() {
        if (playback != null && playback.ready()) playback.toggle();
    }

    private void skip(boolean forward) {
        if (playback != null) playback.skip(forward);
    }

    private void setPlayIcon(ImageButton view, boolean playing, int color) {
        view.setImageDrawable(new UiIcon(playing ? "pause" : "play", color));
        view.setContentDescription(playing ? "Pausar" : "Reproduzir");
    }

    private String lyricAt(int position) {
        if (lyrics == null) return plainLyrics;
        int lo = 0, hi = lyrics.length();
        while (lo < hi) {
            int mid = (lo + hi) / 2;
            if (lyrics.optJSONObject(mid).optLong("at_ms") <= position) lo = mid + 1;
            else hi = mid;
        }
        return lo == 0 ? "" : lyrics.optJSONObject(lo - 1).optString("text");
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
        if (code == AUDIO) {
            startForegroundService(new Intent(this, PlaybackService.class).setAction(PlaybackService.OPEN).setData(uri));
            announce("");
            show(NOW_PLAYING);
        } else if (code == LYRICS) openLyrics(uri);
    }

    private void openLyrics(Uri uri) {
        int request = ++lyricRequest;
        actions.execute(() -> {
            try (InputStream input = getContentResolver().openInputStream(uri);
                 ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                if (input == null) throw new IOException();
                byte[] block = new byte[8192];
                for (int count; (count = input.read(block)) != -1;) {
                    if (bytes.size() + count > 1024 * 1024) throw new IOException();
                    bytes.write(block, 0, count);
                }
                JSONObject parsed = new JSONObject(parseLyrics(bytes.toString(StandardCharsets.UTF_8.name())));
                JSONArray lines = parsed.getJSONArray("lines");
                boolean timed = parsed.getBoolean("synced");
                StringBuilder copy = new StringBuilder();
                if (!timed) for (int i = 0; i < lines.length(); i++)
                    copy.append(lines.getJSONObject(i).getString("text")).append('\n');
                main.post(() -> {
                    if (request != lyricRequest || isDestroyed()) return;
                    lyrics = timed ? lines : null;
                    plainLyrics = copy.toString();
                    announce("Letra adicionada à tela de reprodução.");
                });
            } catch (Exception error) {
                main.post(() -> { if (!isDestroyed() && request == lyricRequest)
                    announce("Não foi possível ler a letra. Limite de 1 MiB."); });
            }
        });
    }

    interface Data { void accept(JSONObject value); }
    interface Failure { void accept(String message); }

    private void fetch(String endpoint, Data success, Failure failure) {
        network.execute(() -> {
            try {
                JSONObject result = account.read(Uri.parse(endpoint));
                main.post(() -> { if (!isDestroyed()) success.accept(result); });
            } catch (Exception error) {
                main.post(() -> { if (!isDestroyed()) failure.accept(explain(error)); });
            }
        });
    }

    private static String explain(Exception error) {
        if (error instanceof SpotifyAccount.ApiError) {
            switch (((SpotifyAccount.ApiError) error).status) {
                case 401: return "Sessão expirada. Reconecte o Spotify nas configurações.";
                case 403: return "O Spotify restringiu este acesso. Confira as permissões do app pessoal e reconecte a conta.";
                case 404: return "Esta coleção não está disponível para a sua conta.";
                case 429: return "Limite de consultas do Spotify. Tente novamente em instantes.";
                default: return error.getMessage();
            }
        }
        if (error instanceof IOException && error.getMessage() != null &&
                (error.getMessage().startsWith("Login cancelado") || error.getMessage().startsWith("Tempo de login")))
            return error.getMessage();
        return "Não foi possível concluir. Confira a conexão e tente novamente.";
    }

    private void openBrowser(Uri address) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, address)); }
        catch (ActivityNotFoundException error) { announce("Instale um navegador para continuar."); }
    }

    private void announce(String message) {
        banner.setText(message);
        banner.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private int dp(float size) { return Math.round(size * getResources().getDisplayMetrics().density); }
    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }
    private LinearLayout body() {
        LinearLayout layout = column();
        layout.setPadding(dp(20), dp(16), dp(20), dp(26));
        return layout;
    }
    private GradientDrawable shape(int color, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        return background;
    }
    private RippleDrawable ripple(int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x2effffff), shape(color, radius), null);
    }
    private TextView text(String content, int size, int color) {
        TextView label = new TextView(this);
        label.setText(content);
        label.setTextColor(color);
        label.setTextSize(size);
        label.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        return label;
    }
    private TextView heading(String content, int size) {
        TextView label = text(content, size, INK);
        label.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        label.setLetterSpacing(-0.025f);
        return label;
    }
    private void section(LinearLayout layout, String title, int size) {
        TextView label = heading(title, size);
        if (Build.VERSION.SDK_INT >= 28) label.setAccessibilityHeading(true);
        label.setPadding(0, dp(16), 0, dp(9));
        layout.addView(label);
    }
    private void note(LinearLayout layout, String copy) {
        TextView label = text(copy, 15, MUTED);
        label.setLineSpacing(dp(3), 1f);
        label.setPadding(0, dp(5), 0, dp(12));
        layout.addView(label);
    }
    private void spacer(LinearLayout parent, int size, boolean horizontal) {
        parent.addView(new Space(this), new LinearLayout.LayoutParams(horizontal ? dp(size) : 1, horizontal ? 1 : dp(size)));
    }
    private Button button(String label, boolean primary, Runnable action) {
        Button view = new Button(this);
        view.setText(label);
        view.setAllCaps(false);
        view.setTextColor(primary ? DARK : INK);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setTextSize(14);
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        view.setPadding(dp(16), dp(9), dp(16), dp(9));
        view.setBackground(ripple(primary ? GREEN : CARD, 16));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(6);
        params.bottomMargin = dp(5);
        view.setLayoutParams(params);
        view.setOnClickListener(button -> action.run());
        return view;
    }
    private void chip(LinearLayout parent, String name, boolean selected, Runnable action) {
        Button chip = button(name, selected, action);
        LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(-2, -2);
        space.setMargins(0, dp(6), dp(7), dp(8));
        chip.setMinWidth(0);
        chip.setMinimumWidth(0);
        chip.setPadding(dp(12), dp(6), dp(12), dp(6));
        chip.setSelected(selected);
        parent.addView(chip, space);
    }
    private ImageButton iconButton(String icon, String label, int tint, int color, int size, Runnable action) {
        ImageButton view = new ImageButton(this);
        view.setImageDrawable(new UiIcon(icon, tint));
        view.setContentDescription(label);
        view.setPadding(dp(size / 4f), dp(size / 4f), dp(size / 4f), dp(size / 4f));
        view.setBackground(ripple(color, size / 2));
        view.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        view.setOnClickListener(button -> action.run());
        return view;
    }
    private EditText field(String hint) {
        EditText view = new EditText(this);
        view.setSingleLine(true);
        view.setHint(hint);
        view.setTextColor(INK);
        view.setHintTextColor(MUTED);
        view.setTextSize(15);
        view.setPadding(dp(14), dp(14), dp(14), dp(14));
        view.setBackground(shape(CARD, 14));
        return view;
    }
    private ImageView cover(int radius) {
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackground(shape(PANEL, radius));
        image.setClipToOutline(true);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refreshPlayer();
            main.postDelayed(this, playback != null && playback.playing() ? 200 : 500);
        }
    };
    @Override protected void onStart() {
        super.onStart();
        bound = bindService(new Intent(this, PlaybackService.class), connection, BIND_AUTO_CREATE);
        main.post(tick);
    }
    @Override protected void onResume() {
        super.onResume();
        visible = true;
        if (authorizedTrack != null) {
            String track = authorizedTrack;
            authorizedTrack = null;
            startTrack(track);
        }
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        if (screen == NOW_PLAYING) show(NOW_PLAYING);
    }
    @Override protected void onPause() { visible = false; super.onPause(); }
    @Override protected void onStop() {
        main.removeCallbacks(tick);
        if (bound) unbindService(connection);
        bound = false;
        playback = null;
        super.onStop();
    }
    @Override public void onBackPressed() {
        if (screen >= 3) show(tab);
        else if (tab != 0) show(0);
        else super.onBackPressed();
    }
    @Override protected void onDestroy() {
        network.shutdownNow();
        actions.shutdownNow();
        artwork.close();
        super.onDestroy();
    }
}
