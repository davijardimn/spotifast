package me.paolino.spotifast;

import android.content.*;
import android.os.*;
import android.provider.MediaStore;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PlaybackTest {
    private static Uri createAudio(Context app) throws Exception {
        ContentValues item = new ContentValues();
        item.put(MediaStore.Audio.Media.DISPLAY_NAME, "spotifast-android-test.wav");
        item.put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav");
        Uri uri = app.getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, item);
        assertNotNull(uri);
        int rate = 8000, length = rate * 2 * 12;
        ByteBuffer wav = ByteBuffer.allocate(44 + length).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + length)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short)1).putShort((short)1).putInt(rate).putInt(rate * 2)
                .putShort((short)2).putShort((short)16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(length);
        try (OutputStream out = app.getContentResolver().openOutputStream(uri)) {
            out.write(wav.array());
        }
        return uri;
    }

    private static View find(View root, String caption, boolean description) {
        if (!root.isShown()) return null;
        CharSequence value = description ? root.getContentDescription()
                : root instanceof TextView ? ((TextView) root).getText() : null;
        if (caption.contentEquals(value == null ? "" : value)) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = find(group.getChildAt(i), caption, description);
                if (result != null) return result;
            }
        }
        return null;
    }

    @Test public void welcomeNavigationAndLocalSettingsAreReachable() {
        try (ActivityScenario<PlayerActivity> activity = ActivityScenario.launch(PlayerActivity.class)) {
            activity.onActivity(a -> {
                View root = a.findViewById(android.R.id.content);
                assertNotNull(find(root, "Conectar Spotify", false));
                assertNull(find(root, "Abrir áudio", false));
                View search = find(root, "Buscar", true);
                assertNotNull(search);
                assertTrue(search.performClick());
                assertNotNull(find(root, "Descubra música", false));
                View library = find(root, "Biblioteca", true);
                assertNotNull(library);
                assertTrue(library.performClick());
                assertNotNull(find(root, "Sua coleção", false));
                View settings = find(root, "Configurações", true);
                assertNotNull(settings);
                assertTrue(settings.performClick());
                assertNotNull(find(root, "Abrir áudio", false));
            });
        }
    }

    @Test public void serviceDecodesDocumentAndSurvivesActivityClosure() throws Exception {
        Context app = ApplicationProvider.getApplicationContext();
        Uri media = createAudio(app);
        CountDownLatch bound = new CountDownLatch(1);
        PlaybackService[] service = new PlaybackService[1];
        ServiceConnection connection = new ServiceConnection() {
            public void onServiceConnected(ComponentName name, IBinder binder) {
                service[0] = ((PlaybackService.LocalBinder) binder).service();
                bound.countDown();
            }
            public void onServiceDisconnected(ComponentName name) { }
        };
        boolean connected = false;
        try {
            try (ActivityScenario<PlayerActivity> activity = ActivityScenario.launch(PlayerActivity.class)) {
                activity.onActivity(a -> {
                    assertEquals("spotify:search:abc", PlayerActivity.canonicalLink("spotify:search:abc"));
                    assertTrue(PlayerActivity.parseLyrics("[00:01]linha").contains("1000"));
                    a.startForegroundService(new Intent(a, PlaybackService.class)
                            .setAction(PlaybackService.OPEN).setData(media));
                });
                connected = app.bindService(new Intent(app, PlaybackService.class), connection, Context.BIND_AUTO_CREATE);
                assertTrue(connected && bound.await(10, TimeUnit.SECONDS));
            }
            Handler main = new Handler(Looper.getMainLooper());
            boolean advanced = false;
            for (int attempt = 0; attempt < 50; attempt++) {
                FutureTask<Boolean> check = new FutureTask<>(() -> service[0].playing() && service[0].position() > 0);
                main.post(check);
                if (check.get(2, TimeUnit.SECONDS)) { advanced = true; break; }
                Thread.sleep(100);
            }
            assertTrue("local playback must advance with Activity closed", advanced);
            FutureTask<Boolean> pause = new FutureTask<>(() -> {
                service[0].toggle();
                return !service[0].playing();
            });
            main.post(pause);
            assertTrue(pause.get(2, TimeUnit.SECONDS));
        } finally {
            if (connected) app.unbindService(connection);
            app.stopService(new Intent(app, PlaybackService.class));
            app.getContentResolver().delete(media, null, null);
        }
    }
}
