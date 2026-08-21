package com.example.iptv.legacy.image;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import com.example.iptv.legacy.model.TerminalCredentials;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.ResponseBody;

public final class SampledImageLoader {
    private static final int MAX_PAYLOAD_BYTES = 12 * 1024 * 1024;
    private static final int CACHE_BYTES = 8 * 1024 * 1024;

    public interface Callback {
        void onLoaded(Bitmap bitmap);
        void onFailed();
    }

    public static final class LoadRequest {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile Call call;

        public void cancel() {
            cancelled.set(true);
            Call active = call;
            if (active != null) {
                active.cancel();
            }
        }
    }

    private final OkHttpClient client;
    private final ExecutorService executor;
    private final Handler mainHandler;
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(CACHE_BYTES) {
        @Override
        protected int sizeOf(String key, Bitmap bitmap) {
            return bitmap.getByteCount();
        }
    };

    public SampledImageLoader() {
        this(new OkHttpClient(), Executors.newFixedThreadPool(2),
                new Handler(Looper.getMainLooper()));
    }

    SampledImageLoader(OkHttpClient client, ExecutorService executor, Handler mainHandler) {
        this.client = client;
        this.executor = executor;
        this.mainHandler = mainHandler;
    }

    public LoadRequest load(final String url, final int width, final int height,
                            final TerminalCredentials credentials, final Callback callback) {
        final LoadRequest request = new LoadRequest();
        final String key = url + "@" + width + "x" + height;
        Bitmap cached = cache.get(key);
        if (cached != null) {
            deliver(request, callback, cached);
            return request;
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap bitmap = null;
                Response response = null;
                try {
                    okhttp3.Request.Builder builder = new okhttp3.Request.Builder().url(url);
                    if (credentials != null) {
                        builder.header("Authorization", "Bearer " + credentials.getToken());
                        builder.header("X-Device-Id", credentials.getDeviceId());
                    }
                    request.call = client.newCall(builder.build());
                    response = request.call.execute();
                    if (!response.isSuccessful() || request.cancelled.get()) {
                        throw new IOException("image request failed");
                    }
                    ResponseBody body = response.body();
                    if (body == null || body.contentLength() > MAX_PAYLOAD_BYTES) {
                        throw new IOException("image payload too large");
                    }
                    byte[] bytes = readBounded(body.byteStream());
                    bitmap = decodeSampled(bytes, Math.max(width, 1), Math.max(height, 1));
                    if (bitmap == null) {
                        throw new IOException("image decode failed");
                    }
                    cache.put(key, bitmap);
                } catch (Exception ignored) {
                    bitmap = null;
                } finally {
                    if (response != null) {
                        response.close();
                    }
                }
                deliver(request, callback, bitmap);
            }
        });
        return request;
    }

    private void deliver(final LoadRequest request, final Callback callback,
                         final Bitmap bitmap) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (request.cancelled.get()) {
                    return;
                }
                if (bitmap == null) {
                    callback.onFailed();
                } else {
                    callback.onLoaded(bitmap);
                }
            }
        });
    }

    private static byte[] readBounded(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > MAX_PAYLOAD_BYTES) {
                throw new IOException("image payload too large");
            }
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private static Bitmap decodeSampled(byte[] bytes, int width, int height) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= width
                && bounds.outHeight / (sample * 2) >= height) {
            sample *= 2;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }
}
