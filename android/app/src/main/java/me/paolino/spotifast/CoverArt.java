package me.paolino.spotifast;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URL;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import javax.net.ssl.HttpsURLConnection;

final class CoverArt {
    private final ExecutorService downloads = Executors.newFixedThreadPool(3);
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(20 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getByteCount(); }
    };

    void bind(ImageView image, String url, int pixels) {
        String key = pixels + ":" + url;
        if (key.equals(image.getTag())) return;
        image.setTag(key);
        image.setImageDrawable(null);
        image.setVisibility(View.GONE);
        Uri address = Uri.parse(url);
        if (!"https".equals(address.getScheme()) || address.getHost() == null) return;
        Bitmap existing = cache.get(key);
        if (existing != null) {
            image.setImageBitmap(existing);
            image.setVisibility(View.VISIBLE);
            return;
        }
        downloads.execute(() -> {
            Bitmap bitmap = read(url, pixels);
            if (bitmap == null) return;
            cache.put(key, bitmap);
            image.post(() -> {
                if (!key.equals(image.getTag())) return;
                image.setImageBitmap(bitmap);
                image.setVisibility(View.VISIBLE);
            });
        });
    }

    private static Bitmap read(String url, int pixels) {
        HttpsURLConnection connection = null;
        try {
            connection = (HttpsURLConnection) new URL(url).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(8000);
            byte[] data;
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) != -1;) {
                    if (bytes.size() + count > 4 * 1024 * 1024) return null;
                    bytes.write(buffer, 0, count);
                }
                data = bytes.toByteArray();
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, options);
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 2 * pixels)
                options.inSampleSize *= 2;
            options.inJustDecodeBounds = false;
            return BitmapFactory.decodeByteArray(data, 0, data.length, options);
        } catch (Exception error) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    void close() { downloads.shutdownNow(); }
}
