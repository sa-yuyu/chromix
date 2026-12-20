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
    interface MutationGuard { boolean check() throws Exception; }
    interface MutationIo {
        JSONArray allCookies() throws Exception;
        void reconnectPage() throws Exception;
        JSONArray getCookies(String url) throws Exception;
        boolean setCookie(JSONObject params) throws Exception;
        void deleteCookie(String name, String domain, String path) throws Exception;
    }
    private interface Operation { JSONArray run(Pending pending, int tabId, boolean incognito) throws Exception; }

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
    private final java.util.function.BooleanSupplier allowIncognito;
    private int active;

    ScriptCookies() { this(() -> false); }

    ScriptCookies(java.util.function.BooleanSupplier allowIncognito) {
        this.allowIncognito = allowIncognito;
    }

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

        JSONArray fetch(int tabId, ScriptCookieQuery query, boolean incognito) throws Exception {
            DevToolsWire page = page(tabId);
            if (!query.domainOnly) {
                return command(page, "Network.getCookies", new JSONObject()
                        .put("urls", new JSONArray().put(query.url.toASCIIString()))).getJSONArray("cookies");
            }
            return allCookies(page, incognito);
        }

        JSONArray allCookies(DevToolsWire page, boolean incognito) throws Exception {
            if (incognito) {
                // On an incognito tab socket, Network.getAllCookies is strictly isolated to the
                // OTR Cookie Store. Storage.getCookies({}) leaks regular profile cookies, and
                // browser-target Storage.getCookies rejects user-created OTR context IDs.
                return command(page, "Network.getAllCookies", new JSONObject()).getJSONArray("cookies");
            }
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

        boolean authorize(MutationGuard guard) throws Exception {
            checkActive();
            // ScriptStore and the document lifecycle belong to the UI thread. Recheck
            // after discovery/selection so work queued earlier cannot bypass revocation.
            FutureTask<Boolean> approval = new FutureTask<>(() -> { checkActive(); return guard.check(); });
            main.post(approval);
            boolean allowed;
            try { allowed = Boolean.TRUE.equals(approval.get(5, TimeUnit.SECONDS)); }
            catch (ExecutionException failure) {
                Throwable cause = failure.getCause();
                if (cause instanceof Exception) throw (Exception) cause;
                throw new IOException("Cookie 操作授权失败");
            } finally { main.removeCallbacks(approval); approval.cancel(false); }
            checkActive();
            return allowed;
        }

        void authorize(Guard guard) throws Exception {
            authorize(() -> { guard.check(); return false; });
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
        return start(contents, callback, (pending, tabId, incognito) -> pending.fetch(tabId, query, incognito));
    }

    Runnable mutate(Object contents, ScriptCookieMutation mutation, Guard guard, Callback callback) throws Exception {
        return mutate(contents, mutation, null, null, () -> { guard.check(); return false; }, callback);
    }

    Runnable mutate(Object contents, ScriptCookieMutation mutation, UserScript script,
            java.util.function.Predicate<String> customScope, MutationGuard guard, Callback callback) throws Exception {
        return start(contents, callback, (pending, tabId, incognito) -> {
            final DevToolsWire[] page = {pending.page(tabId)};
            executeMutation(mutation, script, customScope, () -> pending.authorize(guard), new MutationIo() {
                @Override public JSONArray allCookies() throws Exception {
                    return pending.allCookies(page[0], incognito);
                }
                @Override public void reconnectPage() throws Exception {
                    if (!incognito) {
                        pending.disconnect();
                        page[0] = pending.upgradePage(tabId);
                    }
                }
                @Override public JSONArray getCookies(String url) throws Exception {
                    return pending.command(page[0], "Network.getCookies", new JSONObject()
                            .put("urls", new JSONArray().put(url))).getJSONArray("cookies");
                }
                @Override public boolean setCookie(JSONObject params) throws Exception {
                    return pending.command(page[0], "Network.setCookie", params).getBoolean("success");
                }
                @Override public void deleteCookie(String name, String domain, String path) throws Exception {
                    pending.command(page[0], "Network.deleteCookies", new JSONObject()
                            .put("name", name).put("domain", domain).put("path", path));
                }
            });
            return null;
        });
    }

    static void executeMutation(ScriptCookieMutation mutation, UserScript script,
            java.util.function.Predicate<String> customScope, MutationGuard guard, MutationIo io) throws Exception {
        if ("set".equals(mutation.method)) {
            boolean insecure = "http".equalsIgnoreCase(mutation.url.getScheme());
            boolean checkedHttpOnly = false;
            boolean checkedInsecure = false;
            while (true) {
                boolean liveAllowHttpOnly = guard.check();
                if (mutation.httpOnly && !liveAllowHttpOnly) {
                    throw new IllegalArgumentException("请先在全局和脚本设置中允许访问 HttpOnly Cookie");
                }
                boolean needInsecureCheck = insecure && !checkedInsecure;
                boolean needHttpOnlyCheck = !liveAllowHttpOnly && !checkedHttpOnly;
                if (needInsecureCheck || needHttpOnlyCheck) {
                    JSONArray existing = io.allCookies();
                    if (protectedWrite(existing, mutation.parameters, insecure, !liveAllowHttpOnly)) {
                        throw new IOException("Cookie 写入受限");
                    }
                    io.reconnectPage();
                    if (insecure) checkedInsecure = true;
                    if (!liveAllowHttpOnly) checkedHttpOnly = true;
                    continue;
                }
                if (!io.setCookie(new JSONObject(mutation.parameters))) {
                    throw new IOException("Chrome 拒绝设置 Cookie");
                }
                return;
            }
        }
        JSONArray cookies = io.getCookies(mutation.url.toASCIIString());
        boolean liveAllowHttpOnly = guard.check();
        JSONArray selected = deletionTargets(cookies, mutation, script, customScope, liveAllowHttpOnly);
        for (int i = 0; i < selected.length(); i++) {
            JSONObject cookie = selected.getJSONObject(i);
            if (i > 0) liveAllowHttpOnly = guard.check();
            if (cookie.optBoolean("httpOnly") && !liveAllowHttpOnly) continue;
            // An omitted partitionKey matches only unpartitioned cookies in
            // Network.deleteCookies. Specify the exact path/domain, never a host sweep.
            io.deleteCookie(mutation.name, cookie.getString("domain"), cookie.getString("path"));
        }
    }

    Runnable networkRead(Object contents, String address, Guard guard, Callback callback) throws Exception {
        return start(contents, callback, (pending, tabId, incognito) -> {
            DevToolsWire page = pending.page(tabId);
            pending.authorize(guard);
            JSONArray result = pending.command(page, "Network.getCookies", new JSONObject()
                    .put("urls", new JSONArray().put(address))).getJSONArray("cookies");
            pending.authorize(guard);
            return result;
        });
    }

    // Only metadata participates in conflict checks. Response cookies and GM writes
    // have different HttpOnly authority, but share the same insecure-origin rule.
    static boolean protectedWrite(JSONArray existing, java.util.Map<String, Object> update,
            boolean insecure, boolean protectHttpOnly) throws Exception {
        double now = System.currentTimeMillis() / 1000.0;
        for (int i = 0; i < existing.length(); i++) {
            JSONObject cookie = existing.getJSONObject(i);
            if (cookie.has("partitionKey") || cookie.optBoolean("partitionKeyOpaque")
                    || !cookie.getString("name").equals(update.get("name"))
                    || (!cookie.getBoolean("session") && cookie.getDouble("expires") <= now)) continue;
            String domain = cookie.getString("domain"), path = cookie.getString("path");
            if (protectHttpOnly && cookie.getBoolean("httpOnly")
                    && domain.equalsIgnoreCase((String) update.get("domain")) && path.equals(update.get("path"))) return true;
            if (insecure && cookie.getBoolean("secure")
                    && ScriptRequestCookies.shadowsSecure(update, cookie.getString("name"), domain, path)) return true;
        }
        return false;
    }

    Runnable networkSave(Object contents, String address, java.util.List<java.util.Map<String, Object>> updates,
            Guard guard, Callback callback) throws Exception {
        return start(contents, callback, (pending, tabId, incognito) -> {
            DevToolsWire page = pending.page(tabId);
            JSONArray existing = null;
            pending.authorize(guard);
            if (URI.create(address).getScheme().equalsIgnoreCase("http")) {
                // Include Secure cookies on sibling hosts before accepting a broader Domain cookie.
                existing = pending.allCookies(page, incognito);
                if (!incognito) {
                    pending.disconnect();
                    page = pending.upgradePage(tabId);
                }
            }
            for (java.util.Map<String, Object> update : updates) {
                pending.authorize(guard);
                if (existing != null && protectedWrite(existing, update, true, false)) continue;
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
        if (contents == null) throw new IllegalStateException("来源标签页不可用");
        boolean incognito = ChromeHost.incognito(contents);
        if (incognito && !allowIncognito.getAsBoolean()) {
            throw new IllegalStateException("无痕 Cookie 暂不支持");
        }
        int tabId = ChromeHost.tabId(ScriptBrowser.findTab(contents));
        if (tabId < 0) throw new IllegalStateException("来源标签页不可用");
        Pending pending = new Pending(callback); active++;
        main.postDelayed(pending.timeout, 10_000);
        try {
            pending.task = workers.submit(() -> {
                JSONArray result = null; String error = null; boolean timedOut = false;
                try { result = operation.run(pending, tabId, incognito); }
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
        return select(cookies, script, query, allowHttpOnly, false);
    }

    static JSONArray select(JSONArray cookies, UserScript script, ScriptCookieQuery query, boolean allowHttpOnly,
            boolean incognito) throws Exception {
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
                    .put("hostOnly", !domain.startsWith(".")).put("session", session)
                    .put("storeId", ScriptCookieQuery.storeId(incognito))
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
