package io.github.chromix.script;



import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.core.DevToolsWire;
import io.github.chromix.core.ReloadWorkers;
import android.net.Credentials;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** CDP Cookie client in Chrome's process. No native dispatch numbers or Cookie Java field mappings. */
final class ScriptCookies {
    interface Callback { void complete(JSONArray cookies, String error, boolean timedOut); }
    interface Guard { void check() throws Exception; }
    private interface Operation { JSONArray run(Pending pending, int tabId) throws Exception; }

    static boolean isTimeoutFailure(Throwable failure) {
        int depth = 0;
        for (Throwable cur = failure; cur != null && depth++ < 16; cur = cur.getCause()) {
            if (cur instanceof java.net.SocketTimeoutException || cur instanceof java.util.concurrent.TimeoutException) {
                return true;
            }
        }
        return false;
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService workers = Executors.newFixedThreadPool(2, ReloadWorkers.named("Script-cookies"));
    private int active;

    void close() { workers.shutdownNow(); main.removeCallbacksAndMessages(null); }

    private static void close(LocalSocket socket) {
        if (socket == null) return;
        try { socket.shutdownInput(); } catch (IOException ignored) { }
        try { socket.shutdownOutput(); } catch (IOException ignored) { }
        try { socket.close(); } catch (IOException ignored) { }
    }

    private final class Pending {
        final Callback callback;
        volatile boolean mutationSent;
        final Runnable timeout = () -> finish(null, "Cookie 操作超时" + (mutationSent ? "；写入或删除可能已生效" : ""), true);
        LocalSocket socket;
        String socketName;
        Future<?> task;
        boolean done;
        int sequence;

        Pending(Callback callback) { this.callback = callback; }

        synchronized boolean attach(LocalSocket next) {
            if (done) { close(next); return false; }
            socket = next; return true;
        }

        synchronized void disconnect() { close(socket); socket = null; }

        synchronized boolean cancel() {
            if (done) return false;
            done = true; active--; main.removeCallbacks(timeout);
            disconnect();
            if (task != null) task.cancel(true);
            return true;
        }

        void finish(JSONArray result, String error, boolean timedOut) {
            if (cancel()) callback.complete(result, error, timedOut);
        }

        DevToolsWire connect() throws IOException {
            String[] names = socketName == null
                    ? new String[]{"chrome_devtools_remote_" + Process.myPid(), "chrome_devtools_remote"}
                    : new String[]{socketName};
            for (String name : names) {
                LocalSocket next = new LocalSocket();
                if (!attach(next)) throw new IOException("Cookie 操作已取消");
                try {
                    next.connect(new LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT));
                    next.setSoTimeout(5000);
                    Credentials peer = next.getPeerCredentials();
                    if (peer.getPid() != Process.myPid() || peer.getUid() != Process.myUid()) {
                        throw new IOException("Cookie 调试服务不属于当前 Chrome 进程");
                    }
                    socketName = name;
                    return new DevToolsWire(new BufferedInputStream(next.getInputStream()), next.getOutputStream());
                } catch (IOException failure) { disconnect(); }
            }
            throw new IOException("Chrome 本地 Cookie 调试服务不可用");
        }

        DevToolsWire page(int tabId) throws Exception {
            // Android's tab proxy targets are created by discovery. A direct WebSocket
            // request after cold startup can otherwise fail with "No such target id".
            JSONArray targets = new JSONArray(connect().targets());
            boolean found = false;
            for (int index = 0; index < targets.length(); index++) {
                JSONObject target = targets.getJSONObject(index);
                if (String.valueOf(tabId).equals(target.optString("id"))
                        && "page".equals(target.optString("type"))) { found = true; break; }
            }
            if (!found) throw new IOException("当前标签页的 Cookie 调试入口不可用");
            disconnect();
            return upgradePage(tabId);
        }

        DevToolsWire upgradePage(int tabId) throws IOException {
            DevToolsWire page = connect();
            page.upgrade("/devtools/page/" + tabId);
            return page;
        }

        JSONArray fetch(int tabId, ScriptCookieQuery query) throws Exception {
            DevToolsWire page = page(tabId);
            if (!query.domainOnly) {
                return command(page, "Network.getCookies", new JSONObject()
                        .put("urls", new JSONArray().put(query.url.toASCIIString()))).getJSONArray("cookies");
            }
            return allCookies(page);
        }

        JSONArray allCookies(DevToolsWire page) throws Exception {
            // Storage.getCookies on a page defaults to the default profile, not necessarily that
            // page's profile. Resolve its context explicitly and query the browser target instead.
            String contextId = command(page, "Target.getTargetInfo", new JSONObject())
                    .getJSONObject("targetInfo").getString("browserContextId");
            if (contextId.isEmpty()) throw new IOException("无法确认 Cookie 所属浏览器配置");
            disconnect();
            JSONObject version = new JSONObject(connect().version());
            URI endpoint = URI.create(version.getString("webSocketDebuggerUrl"));
            if (!"ws".equals(endpoint.getScheme()) || endpoint.getRawQuery() != null
                    || endpoint.getRawFragment() != null || endpoint.getRawPath() == null
                    || !endpoint.getRawPath().matches("/devtools/browser(?:/[A-Za-z0-9-]+)?")) {
                throw new IOException("Cookie 调试目标无效");
            }
            disconnect();
            DevToolsWire browser = connect(); browser.upgrade(endpoint.getRawPath());
            return command(browser, "Storage.getCookies", new JSONObject()
                    .put("browserContextId", contextId)).getJSONArray("cookies");
        }

        synchronized void checkActive() throws IOException {
            if (done || Thread.currentThread().isInterrupted()) throw new IOException("Cookie 操作已取消");
        }

        void authorize(Guard guard) throws Exception {
            checkActive();
            // ScriptStore and the document lifecycle belong to the UI thread. Recheck
            // after discovery/selection so work queued earlier cannot bypass revocation.
            FutureTask<Void> approval = new FutureTask<>(() -> { checkActive(); guard.check(); return null; });
            main.post(approval);
            try { approval.get(5, TimeUnit.SECONDS); }
            catch (ExecutionException failure) {
                Throwable cause = failure.getCause();
                if (cause instanceof Exception) throw (Exception) cause;
                throw new IOException("Cookie 操作授权失败");
            } finally { main.removeCallbacks(approval); approval.cancel(false); }
            checkActive();
        }

        JSONObject command(DevToolsWire wire, String method, JSONObject params) throws Exception {
            checkActive();
            int id = ++sequence;
            if ("Network.setCookie".equals(method) || "Network.deleteCookies".equals(method)) mutationSent = true;
            wire.send(new JSONObject().put("id", id).put("method", method).put("params", params).toString());
            for (int events = 0; events < 128; events++) {
                JSONObject message = new JSONObject(wire.receive());
                if (message.optInt("id", -1) != id) continue;
                if (message.has("error")) {
                    int code = message.getJSONObject("error").optInt("code");
                    // Do not surface protocol messages that may contain Cookie values.
                    throw new IOException(code == -32602 ? "Cookie 参数被 Chrome 拒绝"
                            : "Chrome Cookie 操作失败：" + method + "（" + code + "）");
                }
                return message.getJSONObject("result");
            }
            throw new IOException("Cookie 调试事件过多");
        }
    }

    Runnable list(Object contents, ScriptCookieQuery query, Callback callback) throws Exception {
        return start(contents, callback, (pending, tabId) -> pending.fetch(tabId, query));
    }

    Runnable mutate(Object contents, ScriptCookieMutation mutation, Guard guard, Callback callback) throws Exception {
        return mutate(contents, mutation, null, null, guard, callback);
    }

    Runnable mutate(Object contents, ScriptCookieMutation mutation, UserScript script,
            java.util.function.Predicate<String> customScope, Guard guard, Callback callback) throws Exception {
        return start(contents, callback, (pending, tabId) -> {
            DevToolsWire page = pending.page(tabId);
            if ("set".equals(mutation.method)) {
                if (!mutation.allowHttpOnly) {
                    JSONArray existing = pending.command(page, "Network.getCookies", new JSONObject()
                            .put("urls", new JSONArray().put(mutation.url.toASCIIString()))).getJSONArray("cookies");
                    String targetDomain = String.valueOf(mutation.parameters.get("domain"));
                    String targetPath = String.valueOf(mutation.parameters.get("path"));
                    for (int i = 0; i < existing.length(); i++) {
                        JSONObject cookie = existing.getJSONObject(i);
                        if (cookie.optBoolean("httpOnly")
                                && !cookie.has("partitionKey") && !cookie.optBoolean("partitionKeyOpaque")
                                && mutation.name.equals(cookie.optString("name"))
                                && targetDomain.equalsIgnoreCase(cookie.optString("domain"))
                                && targetPath.equals(cookie.optString("path"))) {
                            throw new IOException("请先在全局和脚本设置中允许访问 HttpOnly Cookie");
                        }
                    }
                }
                pending.authorize(guard);
                JSONObject result = pending.command(page, "Network.setCookie", new JSONObject(mutation.parameters));
                if (!result.getBoolean("success")) throw new IOException("Chrome 拒绝设置 Cookie");
            } else {
                JSONArray cookies = pending.command(page, "Network.getCookies", new JSONObject()
                        .put("urls", new JSONArray().put(mutation.url.toASCIIString()))).getJSONArray("cookies");
                JSONArray selected = deletionTargets(cookies, mutation, script, customScope, mutation.allowHttpOnly);
                pending.authorize(guard);
                for (int i = 0; i < selected.length(); i++) {
                    JSONObject cookie = selected.getJSONObject(i);
                    if (i > 0) pending.authorize(guard);
                    // An omitted partitionKey matches only unpartitioned cookies in
                    // Network.deleteCookies. Specify the exact path/domain, never a host sweep.
                    pending.command(page, "Network.deleteCookies", new JSONObject()
                            .put("name", mutation.name).put("domain", cookie.getString("domain"))
                            .put("path", cookie.getString("path")));
                }
            }
            return null;
        });
    }

    Runnable networkRead(Object contents, String address, Guard guard, Callback callback) throws Exception {
        return start(contents, callback, (pending, tabId) -> {
            DevToolsWire page = pending.page(tabId);
            pending.authorize(guard);
            JSONArray result = pending.command(page, "Network.getCookies", new JSONObject()
                    .put("urls", new JSONArray().put(address))).getJSONArray("cookies");
            pending.authorize(guard);
            return result;
        });
    }

    Runnable networkSave(Object contents, String address, java.util.List<java.util.Map<String, Object>> updates,
            Guard guard, Callback callback) throws Exception {
        return start(contents, callback, (pending, tabId) -> {
            DevToolsWire page = pending.page(tabId);
            JSONArray existing = null;
            pending.authorize(guard);
            if (URI.create(address).getScheme().equalsIgnoreCase("http")) {
                // Include Secure cookies on sibling hosts before accepting a broader Domain cookie.
                existing = pending.allCookies(page);
                pending.disconnect(); page = pending.upgradePage(tabId);
            }
            for (java.util.Map<String, Object> update : updates) {
                pending.authorize(guard);
                if (existing != null) {
                    boolean protectedCookie = false;
                    for (int i = 0; i < existing.length(); i++) {
                        JSONObject cookie = existing.getJSONObject(i);
                        if (!cookie.has("partitionKey") && !cookie.optBoolean("partitionKeyOpaque")
                                && cookie.getBoolean("secure") && (cookie.getBoolean("session") || cookie.getDouble("expires") > System.currentTimeMillis() / 1000.0)
                                && ScriptRequestCookies.shadowsSecure(update, cookie.getString("name"), cookie.getString("domain"), cookie.getString("path"))) {
                            protectedCookie = true; break;
                        }
                    }
                    if (protectedCookie) continue;
                }
                if (!pending.command(page, "Network.setCookie", new JSONObject(update)).getBoolean("success"))
                    throw new IOException("Chrome 拒绝保存响应 Cookie");
            }
            return null;
        });
    }

    static String networkHeader(JSONArray cookies, String address, String page) throws Exception {
        java.util.List<ScriptRequestCookies.Stored> source = new java.util.ArrayList<>();
        for (int i = 0; i < cookies.length(); i++) {
            JSONObject c = cookies.getJSONObject(i);
            source.add(new ScriptRequestCookies.Stored(c.getString("name"), c.getString("value"), c.getString("domain"),
                    c.getString("path"), c.optString("sameSite"), c.getBoolean("secure"), c.getBoolean("session"),
                    c.has("partitionKey") || c.optBoolean("partitionKeyOpaque"), c.getDouble("expires")));
        }
        return ScriptRequestCookies.header(source, address, page, System.currentTimeMillis());
    }

    static JSONArray deletionTargets(JSONArray cookies, ScriptCookieMutation mutation) throws Exception {
        return deletionTargets(cookies, mutation, null, null, false);
    }

    static JSONArray deletionTargets(JSONArray cookies, ScriptCookieMutation mutation, UserScript script,
            java.util.function.Predicate<String> customScope, boolean allowHttpOnly) throws Exception {
        JSONArray selected = new JSONArray();
        java.util.Set<String> seen = new java.util.HashSet<>();
        String host = mutation.url.getHost().toLowerCase(java.util.Locale.ROOT);
        String requestPath = mutation.url.getRawPath();
        if (requestPath == null || requestPath.isEmpty()) requestPath = "/";
        for (int i = 0; i < cookies.length(); i++) {
            JSONObject cookie = cookies.getJSONObject(i);
            if (!mutation.name.equals(cookie.getString("name")) || cookie.has("partitionKey")
                    || cookie.optBoolean("partitionKeyOpaque")) continue;
            if (cookie.optBoolean("httpOnly") && !allowHttpOnly) continue;
            String domain = cookie.getString("domain"), path = cookie.getString("path");
            boolean hostOnly = !domain.startsWith(".");
            String cookieHost = (hostOnly ? domain : domain.substring(1)).toLowerCase(java.util.Locale.ROOT);
            if (path.isEmpty() || !path.startsWith("/") || cookieHost.isEmpty()
                    || !(hostOnly ? host.equals(cookieHost) : ScriptCookieQuery.suffix(host, cookieHost))
                    || !ScriptCookieQuery.pathMatches(requestPath, path)
                    || cookie.getBoolean("secure") && !"https".equalsIgnoreCase(mutation.url.getScheme())
                    || !cookie.getBoolean("session") && cookie.getDouble("expires") <= System.currentTimeMillis() / 1000.0) continue;
            if (script != null) {
                String scheme = cookie.getBoolean("secure") ? "https" : mutation.url.getScheme().toLowerCase(java.util.Locale.ROOT);
                String portSuffix = mutation.url.getPort() != -1 && hostOnly ? ":" + mutation.url.getPort() : "";
                String effectiveTarget = scheme + "://" + cookieHost + portSuffix + path;
                if (!script.matches(effectiveTarget) || (customScope != null && !customScope.test(effectiveTarget))) continue;
            }
            if (seen.add(domain + '\0' + path)) selected.put(cookie);
        }
        // Chromium's CookiesRemoveFunction uses CookieDeletionFilter{url, cookie_name}:
        // it removes all matching unpartitioned cookies, including multiple paths.
        if (selected.length() > 512) throw new IllegalArgumentException("待删除的 Cookie 过多，请缩小 URL 范围");
        return selected;
    }

    private Runnable start(Object contents, Callback callback, Operation operation) throws Exception {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Cookie 操作必须在主线程");
        if (active >= 8) throw new IllegalStateException("Cookie 操作过多，请稍后重试");
        if (contents == null || ChromeHost.incognito(contents)) {
            throw new IllegalStateException("无痕 Cookie 暂不支持");
        }
        int tabId = ChromeHost.tabId(ScriptBrowser.findTab(contents));
        if (tabId < 0) throw new IllegalStateException("来源标签页不可用");
        Pending pending = new Pending(callback); active++;
        main.postDelayed(pending.timeout, 10_000);
        try {
            pending.task = workers.submit(() -> {
                JSONArray result = null; String error = null; boolean timedOut = false;
                try { result = operation.run(pending, tabId); }
                catch (Exception failure) {
                    timedOut = isTimeoutFailure(failure);
                    error = failure instanceof IOException || failure instanceof IllegalArgumentException
                            || failure instanceof IllegalStateException ? failure.getMessage() : "Chrome Cookie 操作未完成";
                    if (error == null || error.isEmpty()) error = "Chrome Cookie 操作未完成";
                } finally { pending.disconnect(); }
                JSONArray cookies = result; String message = error; boolean expired = timedOut;
                main.post(() -> pending.finish(cookies, message, expired));
            });
        } catch (RuntimeException failure) { pending.cancel(); throw failure; }
        return () -> pending.cancel();
    }

    static JSONArray select(JSONArray cookies, UserScript script, ScriptCookieQuery query, boolean allowHttpOnly) throws Exception {
        JSONArray result = new JSONArray();
        int bytes = 0; long now = System.currentTimeMillis();
        if (cookies == null) throw new IllegalStateException("Chrome 未返回 Cookie 数据");
        for (int index = 0; index < cookies.length(); index++) {
            JSONObject cookie = cookies.getJSONObject(index);
            String name = cookie.getString("name"), domain = cookie.getString("domain"), path = cookie.getString("path");
            boolean secure = cookie.getBoolean("secure"), httpOnly = cookie.getBoolean("httpOnly");
            boolean session = cookie.getBoolean("session");
            double expires = cookie.getDouble("expires");
            boolean partitioned = cookie.has("partitionKey") || cookie.optBoolean("partitionKeyOpaque");
            if (!query.includes(script, name, domain, path, secure, httpOnly, expires, session,
                    partitioned, allowHttpOnly, now)) continue;
            JSONObject item = new JSONObject().put("name", name).put("value", cookie.getString("value"))
                    .put("domain", domain).put("path", path).put("secure", secure).put("httpOnly", httpOnly)
                    .put("hostOnly", !domain.startsWith(".")).put("session", session).put("storeId", ScriptCookieQuery.CURRENT_STORE)
                    .put("sameSite", switch (cookie.optString("sameSite")) {
                        case "None" -> "no_restriction"; case "Lax" -> "lax"; case "Strict" -> "strict"; default -> "unspecified";
                    });
            if (!session) item.put("expirationDate", expires);
            bytes += item.toString().getBytes(StandardCharsets.UTF_8).length;
            if (result.length() >= 512 || bytes > 128 * 1024) throw new IllegalArgumentException("Cookie 结果过多，请缩小查询范围");
            result.put(item);
        }
        return result;
    }
}
