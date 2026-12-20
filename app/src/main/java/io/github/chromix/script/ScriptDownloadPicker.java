package io.github.chromix.script;


import io.github.chromix.core.ReloadWorkers;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Main-thread picker ownership; document writes run outside the UI thread. */
public final class ScriptDownloadPicker {
    interface Callback { void finish(String uri, String error, boolean aborted, boolean timeout); }
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<Integer, Pending> ACTIVE = new HashMap<>();
    private static final Set<Class<?>> HOSTS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final PickerCodes CODES = new PickerCodes();
    private static int writers;
    public static void host(Class<?> type) { HOSTS.add(type); }
    public static boolean supported(Activity activity) { return HOSTS.stream().anyMatch(type -> type.isInstance(activity)); }

    static void show(Object owner, Activity activity, ScriptDownload file, String name, String mime,
            ScriptNetwork.Cancellation cancel, BooleanSupplier allowed, Callback callback) {
        if (!supported(activity)) throw new IllegalStateException("保存位置选择的 Chrome 回调入口不可用");
        if (activity.isDestroyed() || activity.isFinishing() || !activity.hasWindowFocus())
            throw new IllegalStateException("请选择来源标签页后再下载");
        for (Pending pending : ACTIVE.values()) if (pending.activity.get() == activity)
            throw new IllegalStateException("当前窗口已有保存操作，请完成后重试");
        if (ACTIVE.size() >= 4 || writers >= 4) throw new IllegalStateException("保存操作过多，请稍后重试或重启 Chrome");
        Pending pending = new Pending(owner, activity, file, cancel, allowed, callback, CODES.acquire());
        ACTIVE.put(pending.code, pending);
        try {
            activity.startActivityForResult(intent(name, mime), pending.code);
            pending.selecting = true;
            MAIN.post(pending.monitor);
        } catch (RuntimeException failure) {
            ACTIVE.remove(pending.code);
            CODES.release(pending.code);
            throw failure; // Caller still owns the staged file on launch failure.
        }
    }

    static Intent intent(String name, String mime) {
        return new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(ScriptDownload.mime(mime)).putExtra(Intent.EXTRA_TITLE, ScriptDownload.filename(name))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
    }

    public static boolean result(Activity activity, int request, int result, Intent data) {
        Pending pending = ACTIVE.get(request);
        if (pending == null) return CODES.consumeLate(request);
        if (pending.activity.get() != activity) return false;
        if (pending.copying || pending.done) return true;
        pending.selecting = false;
        if (result != Activity.RESULT_OK) { pending.finish(null, "已取消保存", true); return true; }
        try {
            Uri uri = DocumentResult.singleUri(data);
            if (!pending.valid()) throw new IllegalStateException("页面已离开或脚本已停用");
            if (writers >= 4) throw new IllegalStateException("保存操作过多，请稍后重试或重启 Chrome");
            pending.file.copyStarted();
            Thread writer = ReloadWorkers.thread(() -> {
                String error = null;
                try { pending.file.copyTo(uri, pending.cancel); }
                catch (Exception failure) { error = failure.getMessage() == null ? "保存文件失败" : failure.getMessage(); }
                finally { pending.file.close(); }
                String detail = error;
                MAIN.post(() -> {
                    writers--;
                    if (pending.done) return;
                    try {
                        if (!pending.valid()) pending.finish(null, "页面已离开或下载已取消", true);
                        else pending.finish(detail == null ? uri.toString() : null, detail, false);
                    } catch (RuntimeException failure) { pending.finish(null, "保存授权检查失败", false); }
                });
            }, "Script-download-save");
            writer.setDaemon(true);
            writer.start();
            pending.copying = true;
            writers++;
        } catch (Exception failure) { pending.finish(null, failure.getMessage() == null ? "保存文件失败" : failure.getMessage(), false); }
        return true;
    }

    public static void destroyed(Activity activity) {
        for (Pending pending : new ArrayList<>(ACTIVE.values())) if (pending.activity.get() == activity)
            pending.finish(null, "来源窗口已关闭，保存已取消", true, false, true);
    }
    static void cancelOwner(Object owner) {
        for (Pending pending : new ArrayList<>(ACTIVE.values())) if (pending.owner == owner)
            pending.finish(null, "下载引擎已关闭", true);
    }

    private static final class Pending {
        final Object owner;
        final WeakReference<Activity> activity;
        final ScriptDownload file;
        final ScriptNetwork.Cancellation cancel;
        final BooleanSupplier allowed;
        final Callback callback;
        final int code;
        long deadline = SystemClock.elapsedRealtime() + 300000;
        boolean copying, done, selecting;
        final Runnable monitor = this::check;
        Pending(Object owner, Activity activity, ScriptDownload file, ScriptNetwork.Cancellation cancel,
                BooleanSupplier allowed, Callback callback, int code) {
            this.owner = owner; this.activity = new WeakReference<>(activity); this.file = file;
            this.cancel = cancel; this.allowed = allowed; this.callback = callback; this.code = code;
        }
        boolean valid() {
            Activity target = activity.get();
            return !cancel.cancelled && target != null && !target.isFinishing() && !target.isDestroyed() && allowed.getAsBoolean();
        }
        void check() {
            if (done) return;
            try {
                if (!valid()) { finish(null, "页面已离开或下载已取消", true); return; }
                if (copying ? System.nanoTime() - file.copyProgressNanos() >= java.util.concurrent.TimeUnit.SECONDS.toNanos(60)
                        : SystemClock.elapsedRealtime() >= deadline) { finish(null, "保存操作超时", false, true); return; }
                MAIN.postDelayed(monitor, 250);
            } catch (RuntimeException failure) { finish(null, "保存授权检查失败", false); }
        }
        void finish(String uri, String error, boolean aborted) {
            finish(uri, error, aborted, false, false);
        }
        void finish(String uri, String error, boolean aborted, boolean timeout) {
            finish(uri, error, aborted, timeout, false);
        }
        void finish(String uri, String error, boolean aborted, boolean timeout, boolean activityDestroyed) {
            if (done) return;
            done = true; MAIN.removeCallbacks(monitor);
            if (error != null) cancel.abort();
            Activity target = activity.get();
            boolean destroyed = activityDestroyed || target == null || target.isDestroyed();
            if (selecting && !destroyed) CODES.awaitResult(code);
            else CODES.release(code);
            ACTIVE.remove(code);
            if (selecting && !destroyed) try { target.finishActivity(code); } catch (RuntimeException ignored) { }
            selecting = false;
            // The writer owns the staged file, but a stuck provider must not retain this window's slot.
            if (!copying) file.close();
            callback.finish(uri, error, aborted, timeout);
        }
    }
}
