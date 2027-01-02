package io.github.chromix.script;


import io.github.chromix.core.ReloadWorkers;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;
import android.widget.TextView;
import android.view.View;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Small asynchronous raster icons. No browser Cookie store, page JS, or disk persistence. */
public final class ScriptIcons {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(100), ReloadWorkers.named("Script-icon"));
    private final LruCache<String, Bitmap> cache = new LruCache<>(2 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };
    private final LruCache<String, Long> failed = new LruCache<>(128);
    private final Map<String, List<WeakReference<View>>> pending = new HashMap<>();
    private final java.util.WeakHashMap<View, WeakReference<View>> fallbacks = new java.util.WeakHashMap<>();

    public void close() {
        worker.shutdownNow(); main.removeCallbacksAndMessages(null); pending.clear(); fallbacks.clear();
    }

    public void bind(ImageView view, UserScript script, String sourceUrl) {
        bind(view, script, sourceUrl, null);
    }

    public void bind(ImageView view, UserScript script, String sourceUrl, View fallback) {
        if (fallback != null) fallbacks.put(view, new WeakReference<>(fallback));
        else fallbacks.remove(view);
        bind(view, ScriptDetails.icon(script, sourceUrl), null);
    }

    public void bind(TextView view, String address, Drawable fallback) {
        bind((View) view, address, fallback);
    }

    private void bind(View view, String source, Drawable fallback) {
        String address = ScriptImageSource.address(source);
        Object previous = view.getTag();
        if (address.equals(previous)) {
            if (view instanceof ImageView) {
                setFallbackVisibility(view, view.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            }
            return;
        }
        view.setTag(address);
        if (view instanceof ImageView) {
            ((ImageView) view).setImageDrawable(null); view.setVisibility(View.GONE);
            setFallbackVisibility(view, View.VISIBLE);
        } else ((TextView) view).setCompoundDrawablesRelative(fallback, null, null, null);
        if (address.isEmpty()) return;
        Bitmap saved = cache.get(address);
        if (saved != null) { display(view, saved); return; }
        Long failure = failed.get(address);
        if (failure != null && android.os.SystemClock.elapsedRealtime() - failure < 60_000) return;
        List<WeakReference<View>> waiting = pending.get(address);
        if (waiting != null) { waiting.add(new WeakReference<>(view)); return; }
        waiting = new ArrayList<>(); waiting.add(new WeakReference<>(view)); pending.put(address, waiting);
        try { worker.execute(() -> {
            Bitmap bitmap = null;
            try { bitmap = decode(ScriptImageSource.read(address, new ScriptNetwork.Cancellation())); } catch (Exception ignored) { }
            Bitmap result = bitmap;
            main.post(() -> {
                List<WeakReference<View>> views = pending.remove(address);
                if (result != null) cache.put(address, result);
                else failed.put(address, android.os.SystemClock.elapsedRealtime());
                if (views != null && result != null) for (WeakReference<View> ref : views) {
                    View image = ref.get();
                    if (image != null && address.equals(image.getTag())) display(image, result);
                }
            });
        }); } catch (java.util.concurrent.RejectedExecutionException busy) { pending.remove(address); }
    }

    private void display(View view, Bitmap bitmap) {
        if (view instanceof ImageView) {
            ((ImageView) view).setImageBitmap(bitmap); view.setVisibility(View.VISIBLE);
            setFallbackVisibility(view, View.GONE);
        } else {
            Drawable drawable = new BitmapDrawable(view.getResources(), bitmap);
            int size = Math.round(18 * view.getResources().getDisplayMetrics().density);
            drawable.setBounds(0, 0, size, size);
            ((TextView) view).setCompoundDrawablesRelative(drawable, null, null, null);
        }
    }

    private void setFallbackVisibility(View image, int visibility) {
        WeakReference<View> ref = fallbacks.get(image);
        View fallback = ref == null ? null : ref.get();
        if (fallback != null) fallback.setVisibility(visibility);
    }

    static Bitmap decode(byte[] bytes) {
        BitmapFactory.Options options = new BitmapFactory.Options(); options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0 || options.outWidth > 8192 || options.outHeight > 8192) return null;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) > 128 * options.inSampleSize) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }
}
