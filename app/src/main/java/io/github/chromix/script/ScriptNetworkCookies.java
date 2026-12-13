package io.github.chromix.script;

import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.json.JSONArray;

/** Joins background HTTP with Chrome's UI-owned document authorization and Cookie client. */
final class ScriptNetworkCookies implements ScriptNetwork.CookieAccess {
    interface Authorization { void check(String address) throws Exception; }
    private interface Operation { Runnable start(Object contents, ScriptCookies.Guard guard, ScriptCookies.Callback callback) throws Exception; }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScriptCookies cookies;
    private final Supplier<Object> contents;
    private final String page;
    private final Authorization authorization;
    private final ScriptNetwork.Cancellation cancellation;
    private boolean crossSite;

    ScriptNetworkCookies(ScriptCookies cookies, Supplier<Object> contents, String page,
            Authorization authorization, ScriptNetwork.Cancellation cancellation) {
        this.cookies = cookies; this.contents = contents; this.page = page;
        this.authorization = authorization; this.cancellation = cancellation;
    }

    @Override public String load(String address, long deadline) throws IOException {
        crossSite |= !ScriptRequestCookies.sameSite(address, page);
        JSONArray result = await(address, deadline, (owner, guard, callback) -> cookies.networkRead(owner, address, guard, callback));
        try { return ScriptCookies.networkHeader(result, address, crossSite ? "" : page); }
        catch (Exception failure) { throw new IOException("无法选择请求 Cookie"); }
    }

    @Override public void save(String address, List<String> headers, long deadline) throws IOException {
        List<Map<String, Object>> updates = ScriptRequestCookies.response(headers, address, crossSite ? "" : page);
        if (!updates.isEmpty()) await(address, deadline, (owner, guard, callback) -> cookies.networkSave(owner, address, updates, guard, callback));
    }

    static IOException wrapFailure(String error, boolean timedOut) {
        return timedOut ? new SocketTimeoutException(error) : new IOException(error);
    }

    private JSONArray await(String address, long deadline, Operation operation) throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IOException("网络 Cookie 不能阻塞主线程");
        CompletableFuture<JSONArray> result = new CompletableFuture<>();
        AtomicReference<Runnable> stop = new AtomicReference<>();
        ScriptCookies.Guard guard = () -> {
            cancellation.check();
            if (System.nanoTime() >= deadline || result.isCancelled()) throw new SocketTimeoutException("请求超时");
            authorization.check(address);
        };
        Runnable start = () -> {
            try {
                guard.check();
                stop.set(operation.start(contents.get(), guard, (value, error, timedOut) -> {
                    if (error == null) result.complete(value);
                    else result.completeExceptionally(wrapFailure(error, timedOut));
                }));
                if (result.isCancelled() || cancellation.cancelled) stop.get().run();
            } catch (Exception failure) { result.completeExceptionally(failure); }
        };
        cancellation.onAbort(() -> result.completeExceptionally(new IOException("请求已取消")));
        main.post(start);
        try {
            cancellation.check();
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new SocketTimeoutException("请求超时");
            JSONArray value = result.get(remaining, TimeUnit.NANOSECONDS);
            cancellation.check();
            return value;
        } catch (TimeoutException expired) {
            throw new SocketTimeoutException("请求超时");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new IOException("请求已取消");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof SocketTimeoutException) throw (SocketTimeoutException) failure.getCause();
            // Error strings deliberately omit cookie values and protocol contents.
            throw new IOException("Chrome 网络 Cookie 操作失败：" + failure.getCause().getMessage());
        } finally {
            cancellation.onAbort(null);
            result.cancel(false); main.removeCallbacks(start);
            main.post(() -> { Runnable cancel = stop.get(); if (cancel != null) cancel.run(); });
        }
    }
}
