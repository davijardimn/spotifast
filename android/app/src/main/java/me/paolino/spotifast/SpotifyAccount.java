package me.paolino.spotifast;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.concurrent.TimeUnit;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;

/** Personal Web API grant, using the redirect registered by Spotifast desktop users. */
final class SpotifyAccount {
    static final String REDIRECT = "http://127.0.0.1:8989/login";
    private static final String KEY = "spotifast.webapi";
    private final SharedPreferences prefs;
    static final String PLAYBACK_CLIENT = "65b708073fc0480ea92a077233ca87bd";
    private final boolean playback;
    private final SecureRandom random = new SecureRandom();

    SpotifyAccount(Context context, boolean playback) {
        this.playback = playback;
        prefs = context.getSharedPreferences(playback ? "spotify.playback" : "spotify", Context.MODE_PRIVATE);
    }

    interface Browser { void open(Uri uri); }

    private static String encode(byte[] data) {
        return Base64.encodeToString(data, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private String nonce(int size) {
        byte[] bytes = new byte[size];
        random.nextBytes(bytes);
        return encode(bytes);
    }

    void login(String id, Browser browser) throws Exception {
        if (!id.matches("[0-9a-fA-F]{32}")) throw new IOException("Client ID inválido");
        int port = playback ? 8898 : 8989;
        String redirect = "http://127.0.0.1:" + port + "/login";
        String verifier = nonce(48), state = nonce(24);
        String challenge = encode(MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        try (ServerSocket server = new ServerSocket()) {
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port));
            server.setSoTimeout(1000);
            browser.open(Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
                    .appendQueryParameter("client_id", id).appendQueryParameter("response_type", "code")
                    .appendQueryParameter("redirect_uri", redirect).appendQueryParameter("state", state)
                    .appendQueryParameter("code_challenge_method", "S256")
                    .appendQueryParameter("code_challenge", challenge)
                    .appendQueryParameter("scope", playback ? "streaming" : "user-library-read playlist-read-private playlist-read-collaborative user-read-recently-played user-read-private").build());
            long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
            while (!Thread.currentThread().isInterrupted() && System.nanoTime() < deadline) {
                try (Socket conn = server.accept()) {
                    conn.setSoTimeout(3000);
                    InputStream in = new BufferedInputStream(conn.getInputStream());
                    ByteArrayOutputStream line = new ByteArrayOutputStream();
                    int b;
                    while (line.size() < 8192 && (b = in.read()) >= 0 && b != '\n') line.write(b);
                    String[] request = line.toString("US-ASCII").trim().split(" ");
                    if (request.length != 3 || !request[0].equals("GET")) continue;
                    Uri callback = Uri.parse(request[1]);
                    if (!"/login".equals(callback.getPath()) || !state.equals(callback.getQueryParameter("state"))) continue;
                    conn.getOutputStream().write(("HTTP/1.0 200 OK\r\nContent-Type: text/plain; charset=UTF-8\r\nCache-Control: no-store\r\n\r\nVolte ao Spotifast.").getBytes(StandardCharsets.UTF_8));
                    String code = callback.getQueryParameter("code");
                    if (code == null) throw new IOException("Login cancelado");
                    JSONObject token = exchange(new Uri.Builder().appendQueryParameter("grant_type","authorization_code")
                            .appendQueryParameter("client_id",id).appendQueryParameter("redirect_uri",redirect)
                            .appendQueryParameter("code",code).appendQueryParameter("code_verifier",verifier));
                    save(id, token);
                    return;
                } catch (SocketTimeoutException ignored) { }
            }
        }
        throw new IOException("Tempo de login esgotado");
    }

    private synchronized SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY)) return (SecretKey) store.getKey(KEY, null);
        KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    private void save(String id, JSONObject token) throws Exception {
        token.put("client", id);
        token.put("expiry", System.currentTimeMillis() + token.getLong("expires_in") * 1000L);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        String encrypted = encode(cipher.getIV()) + "." + encode(cipher.doFinal(token.toString().getBytes(StandardCharsets.UTF_8)));
        if (!prefs.edit().putString("grant", encrypted).commit()) throw new IOException("Falha ao salvar sessão");
    }

    private JSONObject load() throws Exception {
        String encrypted = prefs.getString("grant", "");
        if (encrypted.isEmpty()) throw new IOException("Entre com Spotify primeiro");
        String[] parts = encrypted.split("\\.");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], Base64.URL_SAFE)));
        return new JSONObject(new String(cipher.doFinal(Base64.decode(parts[1], Base64.URL_SAFE)), StandardCharsets.UTF_8));
    }

    boolean connected() { return prefs.contains("grant"); }

    String clientId() throws Exception { return load().getString("client"); }

    synchronized void logout() { prefs.edit().remove("grant").apply(); }

    JSONObject read(Uri uri) throws Exception {
        if (!"https".equals(uri.getScheme()) || !"api.spotify.com".equals(uri.getHost())) throw new IOException("Destino inválido");
        String token = token();
        HttpsURLConnection http = connection(uri.toString());
        try {
            http.setRequestProperty("Authorization", "Bearer " + token);
            return response(http);
        } finally { http.disconnect(); }
    }

    private static HttpsURLConnection connection(String url) throws IOException {
        HttpsURLConnection http = (HttpsURLConnection)new URL(url).openConnection();
        http.setConnectTimeout(15000);
        http.setReadTimeout(20000);
        http.setInstanceFollowRedirects(false);
        return http;
    }

    synchronized String token() throws Exception {
        JSONObject grant = load();
        if (grant.getLong("expiry") <= System.currentTimeMillis() + 90000) {
            String refresh = grant.getString("refresh_token"), id = grant.getString("client");
            grant = exchange(new Uri.Builder().appendQueryParameter("grant_type","refresh_token")
                    .appendQueryParameter("client_id",id).appendQueryParameter("refresh_token",refresh));
            if (!grant.has("refresh_token")) grant.put("refresh_token",refresh);
            save(id, grant);
        }
        return grant.getString("access_token");
    }

    private static JSONObject exchange(Uri.Builder parameters) throws Exception {
        HttpsURLConnection http = connection("https://accounts.spotify.com/api/token");
        try {
            http.setRequestMethod("POST");
            http.setDoOutput(true);
            http.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            try (OutputStream out = http.getOutputStream()) {
                out.write(parameters.build().getEncodedQuery().getBytes(StandardCharsets.UTF_8));
            }
            return response(http);
        } finally { http.disconnect(); }
    }

    static final class ApiError extends IOException {
        final int status;

        ApiError(int status) {
            super("Spotify respondeu HTTP " + status);
            this.status = status;
        }
    }

    private static JSONObject response(HttpsURLConnection http) throws Exception {
        int status = http.getResponseCode();
        if (status != 200) throw new ApiError(status);
        try (InputStream in = http.getInputStream()) {
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            byte[] block = new byte[8192];
            int size;
            while ((size = in.read(block)) >= 0) {
                if (data.size() + size > 2*1024*1024) throw new IOException("Resposta muito grande");
                data.write(block, 0, size);
            }
            return new JSONObject(data.toString("UTF-8"));
        }
    }
}
