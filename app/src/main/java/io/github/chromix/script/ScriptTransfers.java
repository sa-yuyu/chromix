// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.script.ScriptEngine.Instance;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ReloadWorkers;
import android.os.Handler;
import android.content.Context;
import android.util.Log;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** One network queue per engine. Only the main thread mutates per-instance transfer state. */
final class ScriptTransfers {
    static final class State {
        private final Map<String, ScriptNetwork.Cancellation> requests = new HashMap<>();
        private final Map<String, ScriptDownloadStream> downloads = new HashMap<>();
        private final Map<String, NetworkResponse> responses = new HashMap<>();

        boolean busy() { return !requests.isEmpty(); }
        boolean ready() { return responses.values().stream().anyMatch(NetworkResponse::ready); }
    }

    private final ScriptEngine engine;
    private final Handler main;
    private final Context context;
    private final ModuleLog log;
    private final ScriptCookies cookies;
    private final java.util.concurrent.ThreadPoolExecutor network = new java.util.concurrent.ThreadPoolExecutor(
            3, 3, 0, java.util.concurrent.TimeUnit.MILLISECONDS, new java.util.concurrent.LinkedBlockingQueue<>(), ReloadWorkers.named("Script-network"));

    ScriptTransfers(ScriptEngine engine, Handler main, Context context, ModuleLog log, ScriptCookies cookies) {
        this.engine = engine;
        this.main = main;
        this.context = context;
        this.log = log;
        this.cookies = cookies;
    }

    void shutdown() { network.shutdownNow(); }

    // Engine shutdown cancels requests and removes posted callbacks. Only the winner
    // owns the pending MediaStore file, including the handoff to the save picker.
    static void postDownload(Handler main, ScriptNetwork.Cancellation cancel, ScriptDownload file, Runnable publish) {
        AtomicBoolean waiting = new AtomicBoolean(true);
        Runnable abandon = () -> {
            if (waiting.compareAndSet(true, false)) file.close();
        };
        cancel.onAbort(abandon);
        if (!main.post(() -> {
            if (!waiting.compareAndSet(true, false)) return;
            cancel.onAbort(null);
            publish.run();
        })) abandon.run();
    }

    void awaitClosed() throws InterruptedException {
        if (!network.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) {
            android.util.Log.w("Chromix", "Network cleanup delayed");
            network.awaitTermination(Long.MAX_VALUE, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    private static final class NetworkResponse {
        final String script, id, mime;
        final ScriptNetwork.Cancellation cancel;
        final ScriptResponseStream stream;
        long offset;
        boolean headersQueued;
        boolean download;
        JSONObject completion;
        NetworkResponse(String script, String id, String mime, ScriptNetwork.Cancellation cancel, int timeout, Runnable onReady) {
            this(script, id, mime, cancel, timeout, false, onReady);
        }
        NetworkResponse(String script, String id, String mime, ScriptNetwork.Cancellation cancel, int timeout, boolean immediate, Runnable onReady) {
            this.script = script; this.id = id; this.mime = mime; this.cancel = cancel;
            stream = new ScriptResponseStream(cancel, timeout, immediate, onReady);
        }
        boolean ready() {
            return !cancel.cancelled && (headersQueued || stream.failure != null)
                    && stream.ready(!download || completion != null);
        }
    }

    private Runnable streamWaker(Instance session) {
        AtomicBoolean queued = new AtomicBoolean();
        return () -> {
            if (queued.compareAndSet(false, true)) {
                main.post(() -> {
                    queued.set(false);
                    engine.wakePumpNow(session);
                });
            }
        };
    }

    private static byte[] boundedRequestBody(JSONObject data) throws Exception {
        byte[] body = null;
        if (data.has("body")) {
            String rawBody = data.getString("body");
            if (rawBody.length() > ScriptBridgeWire.MAX_BASE64_CHARS) throw new IllegalArgumentException("请求体超过 16 MiB 上限");
            body = java.util.Base64.getDecoder().decode(rawBody);
        } else if (data.has("data") && !data.isNull("data")) {
            String rawText = data.getString("data");
            if (rawText.length() > ScriptBridgeWire.MAX_BODY_BYTES) throw new IllegalArgumentException("请求体超过 16 MiB 上限");
            body = rawText.getBytes(StandardCharsets.UTF_8);
        }
        if (body != null && body.length > ScriptBridgeWire.MAX_BODY_BYTES) throw new IllegalArgumentException("请求体超过 16 MiB 上限");
        return body;
    }

    void xhr(Instance session, ScriptStore.Entry entry, String id, JSONObject data) throws Exception {
        String scriptId = entry.id;
        if (!ScriptEngine.grant(entry.script, "GM_xmlhttpRequest", "GM.xmlHttpRequest", "GM.xmlhttpRequest")) throw new IllegalArgumentException("未授权的网络请求");
        if (ScriptEngine.documentCount(session, s -> s.transfers.requests.size()) >= 8) throw new IllegalArgumentException("最多 8 个并发请求");
        Map<String, String> headers = new HashMap<>();
        JSONObject input = data.getJSONObject("headers");
        for (java.util.Iterator<String> keys = input.keys(); keys.hasNext();) {
            String name = keys.next(); headers.put(name, input.getString(name));
        }
        if (data.optBoolean("anonymous")) headers.keySet().removeIf(name -> name.equalsIgnoreCase("Cookie") || name.equalsIgnoreCase("Cookie2"));
        byte[] body = boundedRequestBody(data);
        String address = data.getString("url"), method = data.getString("method");
        String overrideMime = data.optString("overrideMimeType");
        if (overrideMime.length() > 256 || overrideMime.contains("\r") || overrideMime.contains("\n")) throw new IllegalArgumentException("无效的 MIME 类型");
        ScriptNetwork.Redirect redirect = ScriptNetwork.redirect(data.optString("redirect", "follow"));
        boolean streamResponse = "stream".equals(data.optString("responseType"));
        ScriptNetwork.Authentication authentication = data.has("user") || data.has("password")
                ? new ScriptNetwork.Authentication(data.optString("user"), data.optString("password")) : null;
        boolean upload = data.optBoolean("upload");
        int timeout = requestTimeout(data);
        ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation(); session.transfers.requests.put(scriptId + ":" + id, cancel);
        NetworkResponse transfer = new NetworkResponse(scriptId, id, overrideMime, cancel, timeout, streamResponse, streamWaker(session));
        session.transfers.responses.put(scriptId + ":" + id, transfer);
        ScriptNetwork.CookieAccess cookieAccess = networkCookies(session, scriptId, cancel, data.optBoolean("anonymous"));
        long started = android.os.SystemClock.elapsedRealtime();
        submitNetwork(session, scriptId, id, cancel, timeout, () -> {
            ScriptNetwork.Observer observer = new ScriptNetwork.Observer() {
                private int sequence;
                private void send(String phase, JSONObject result, long loaded, long total) {
                    try {
                        JSONObject event = new JSONObject().put("id", id).put("event", "xhrEvent").put("more", true).put("phase", phase)
                                .put("sequence", ++sequence).put("result", result).put("loaded", loaded).put("total", total);
                        main.post(() -> {
                            if (!engine.currentInstance(session) || cancel.cancelled || engine.authorized(session, scriptId) == null) return;
                            // Keep headers and the upload endpoints; coalesce only intermediate progress.
                            boolean intermediate = phase.equals("progress") || phase.equals("upload") && loaded > 0 && loaded < total;
                            if (intermediate) session.replies.removeIf(item -> "xhrEvent".equals(item.optString("event"))
                                    && id.equals(item.optString("id")) && phase.equals(item.optString("phase"))
                                    && (phase.equals("progress") || item.optLong("loaded") > 0 && item.optLong("loaded") < item.optLong("total")));
                            if (phase.equals("headers")) transfer.headersQueued = true;
                            engine.enqueueReply(session, event);
                        });
                    } catch (Exception ignored) { }
                }
                @Override public void headers(ScriptNetwork.Response result) {
                    try { send("headers", xhrResponse(result, overrideMime), 0, -1); } catch (Exception ignored) { }
                }
                @Override public void progress(ScriptNetwork.Response result, long loaded, long total) {
                    try { transfer.stream.flush(); } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
                    // Renderer-visible progress follows acknowledged body chunks.
                }
                @Override public void upload(long loaded, long total) { if (upload) send("upload", null, loaded, total); }
            };
            try {
                ScriptNetwork.Response result = ScriptNetwork.xhr(address, method, headers, body, timeout,
                        url -> ScriptNetwork.allowed(entry.script, session.url, url), cancel, transfer.stream,
                        64L * 1024 * 1024, observer, authentication, cookieAccess, redirect);
                transfer.stream.complete(result);
                if (log.recording() || result.status >= 400) log.networkResult(
                        "GM 请求 · " + ModuleLog.scriptName(entry.script.name), result.status,
                        "请求地址　" + ModuleLog.safeUrl(address) + "\n最终地址　" + ModuleLog.safeUrl(result.url)
                                + "\n方法　" + method + "\n接收　" + result.loaded + " bytes\n耗时　"
                                + (android.os.SystemClock.elapsedRealtime() - started) + " ms");
            } catch (Exception failure) {
                if (!cancel.cancelled) log.failure(ModuleLog.Source.SCRIPT, scriptId + ":xhr", "GM 请求失败",
                        ModuleLog.scriptName(entry.script.name) + "\n请求地址　" + ModuleLog.safeUrl(address), failure);
                transfer.stream.fail(failure instanceof java.io.UncheckedIOException io ? io.getCause() : failure);
            }
        });
    }

    void chunk(Instance session, ScriptStore.Entry entry, JSONObject data) throws Exception {
        String scriptId = entry.id;
        if (!ScriptEngine.grant(entry.script, "GM_download", "GM.download")) throw new IllegalArgumentException("未授权的下载操作");
        ScriptDownloadStream stream = session.transfers.downloads.get(scriptId + ":" + data.getString("transfer"));
        if (stream == null) throw new IllegalStateException("下载已结束或不存在");
        long offset = data.getLong("offset");
        if (data.getDouble("offset") != offset) throw new IllegalArgumentException("无效的分块偏移");
        stream.append(offset, data.getString("base64"), data.getBoolean("last"));
    }

    void download(Instance session, ScriptStore.Entry entry, String id, JSONObject data, JSONObject reply) throws Exception {
        String scriptId = entry.id;
        if (!ScriptEngine.grant(entry.script, "GM_download", "GM.download")) throw new IllegalArgumentException("未授权的下载操作");
        if (ScriptEngine.documentCount(session, s -> s.transfers.requests.size()) >= 8) throw new IllegalArgumentException("最多 8 个并发请求");
        String name = ScriptDownload.filename(data.getString("name"));
        boolean saveAs = data.optBoolean("saveAs");
        Map<String, String> headers = new HashMap<>();
        JSONObject input = data.optJSONObject("headers");
        if (input != null) for (java.util.Iterator<String> keys = input.keys(); keys.hasNext();) {
            String key = keys.next(); headers.put(key, input.getString(key));
        }
        boolean streamed = data.has("streamSize"), blob = data.has("base64") || streamed, anonymous = data.optBoolean("anonymous");
        if (anonymous) headers.keySet().removeIf(key -> key.equalsIgnoreCase("Cookie") || key.equalsIgnoreCase("Cookie2"));
        byte[] body = boundedRequestBody(data);
        ScriptNetwork.Authentication authentication = data.has("user") || data.has("password")
                ? new ScriptNetwork.Authentication(data.optString("user"), data.optString("password")) : null;
        String address = data.optString("url"), encoded = data.optString("base64"), method = data.optString("method", "GET");
        if (encoded.length() > 22 * 1024 * 1024) throw new IllegalArgumentException("下载数据超过 16 MiB 上限");
        ScriptNetwork.Redirect redirect = ScriptNetwork.redirect(data.optString("redirect", "follow"));
        int timeout = requestTimeout(data);
        ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation();
        long streamSize = streamed ? data.getLong("streamSize") : 0;
        if (streamed && data.getDouble("streamSize") != streamSize) throw new IllegalArgumentException("无效的下载大小");
        if (streamed) ScriptDownload.checkSize(streamSize);
        ScriptDownloadStream stream = streamed ? new ScriptDownloadStream(streamSize, Math.max(0, timeout), cancel) : null;
        NetworkResponse responseBody = !blob && data.optBoolean("returnBody")
                ? new NetworkResponse(scriptId, id, "application/octet-stream", cancel, timeout, streamWaker(session)) : null;
        if (responseBody != null) {
            responseBody.download = true; responseBody.headersQueued = true;
            session.transfers.responses.put(scriptId + ":" + id, responseBody);
        }
        session.transfers.requests.put(scriptId + ":" + id, cancel);
        if (stream != null) session.transfers.downloads.put(scriptId + ":" + id, stream);
        ScriptNetwork.CookieAccess cookieAccess = networkCookies(session, scriptId, cancel, blob || anonymous);
        submitNetwork(session, scriptId, id, cancel, timeout, () -> {
            ScriptDownload download = null;
            ScriptNetwork.Progress progress = new ScriptNetwork.Progress() {
                private int sequence;
                @Override public void update(long loaded, long total) {
                    if (!data.optBoolean("progress") && !blob) return;
                    int next = ++sequence;
                    main.post(() -> {
                        if (!engine.currentInstance(session) || cancel.cancelled || engine.authorized(session, scriptId) == null) return;
                        try {
                            session.replies.removeIf(item -> "downloadProgress".equals(item.optString("event")) && id.equals(item.optString("id")));
                            engine.enqueueReply(session, new JSONObject().put("id", id).put("event", "downloadProgress").put("more", true)
                                    .put("sequence", next).put("loaded", loaded).put("total", total));
                        } catch (Exception ignored) { }
                    });
                }
            };
            try {
                cancel.check(); download = new ScriptDownload(context, name);
                String mime;
                JSONObject outcome = new JSONObject().put("name", name);
                try (java.io.OutputStream output = download.open()) {
                    if (stream != null) {
                        main.post(() -> {
                            if (!engine.currentInstance(session) || cancel.cancelled || engine.authorized(session, scriptId) == null) return;
                            try { engine.enqueueReply(session, new JSONObject().put("id", id).put("event", "downloadReady").put("more", true)); }
                            catch (Exception ignored) { }
                        });
                        long loaded = stream.transferTo(output, progress);
                        mime = data.optString("mime", "application/octet-stream");
                        outcome.put("loaded", loaded).put("total", loaded).put("lengthComputable", true);
                    } else if (blob) {
                        byte[] bytes = java.util.Base64.getDecoder().decode(encoded);
                        cancel.check(); output.write(bytes); mime = data.optString("mime", "application/octet-stream");
                        progress.update(bytes.length, bytes.length);
                        outcome.put("loaded", bytes.length).put("total", bytes.length).put("lengthComputable", true);
                    } else {
                        ScriptNetwork.Response result = ScriptNetwork.transfer(address, method, headers, body,
                                timeout, url -> ScriptNetwork.allowed(entry.script, session.url, url), cancel,
                                responseBody == null ? output : responseBody.stream.tee(output),
                                ScriptDownload.MAX_BYTES, progress, null, authentication, cookieAccess, redirect);
                        if (result.status < 200 || result.status >= 300) throw new ScriptNetwork.HttpStatusException(result.status);
                        mime = result.mime;
                        outcome.put("loaded", result.loaded).put("total", Math.max(0, result.total))
                                .put("lengthComputable", result.total >= 0).put("status", result.status).put("finalUrl", result.url)
                                .put("statusText", result.statusText).put("responseHeaders", result.headers);
                        if (responseBody != null) responseBody.stream.complete(result);
                    }
                }
                cancel.check();
                ScriptDownload completed = download;
                String contentType = mime;
                postDownload(main, cancel, completed, () -> {
                    boolean handedToPicker = false;
                    try {
                        if (cancel.cancelled || session.transfers.requests.get(scriptId + ":" + id) != cancel) return;
                        if (!engine.currentInstance(session)) throw new IllegalStateException("页面已离开，请求已取消");
                        if (engine.authorized(session, scriptId) == null) throw new IllegalStateException("脚本已停用、修改或删除");
                        if (saveAs) {
                            Object contents = session.contents();
                            android.app.Activity activity = ScriptBrowser.activity(contents);
                            if (!ChromeHost.foreground(activity, contents)) throw new IllegalStateException("请选择来源标签页后再下载");
                            ScriptDownloadPicker.show(engine, activity, completed, name, contentType, cancel,
                                    () -> engine.authorized(session, scriptId) != null, (uri, error, aborted, timedOut) -> {
                                        // Revoke/leave may already have removed this request and queued its error.
                                        if (session.transfers.requests.get(scriptId + ":" + id) != cancel) return;
                                        try {
                                            if (error != null) {
                                                reply.put("error", error).put("aborted", aborted).put("timeout", timedOut);
                                                if (aborted) log.diagnostic(ModuleLog.Source.SCRIPT,
                                                        "GM 下载 · " + ModuleLog.scriptName(entry.script.name), "保存已取消", "阶段　选择位置或写入目标文件");
                                                else log.event(ModuleLog.Source.SCRIPT, "GM 下载 · " + ModuleLog.scriptName(entry.script.name),
                                                        timedOut ? "保存超时" : "保存失败", "阶段　选择位置或写入目标文件");
                                            } else downloadResult(reply, outcome, entry.script.name, name, uri);
                                        } catch (Exception failure) {
                                            try { reply.put("error", String.valueOf(failure.getMessage())); } catch (Exception ignored) { }
                                        }
                                        finishDownload(session, scriptId, id, reply, responseBody);
                                    });
                            handedToPicker = true;
                            session.transfers.downloads.remove(scriptId + ":" + id);
                            engine.enqueueReply(session, new JSONObject().put("id", id).put("event", "downloadSaving").put("more", true));
                            return;
                        }
                        downloadResult(reply, outcome, entry.script.name, name, completed.publish(contentType));
                    } catch (Exception failure) {
                        log.failure(ModuleLog.Source.SCRIPT, scriptId + ":save", "GM 下载保存失败",
                                ModuleLog.scriptName(entry.script.name) + "\n阶段　发布文件或打开保存位置选择器", failure);
                        try { reply.put("error", String.valueOf(failure.getMessage())); } catch (Exception ignored) { }
                    } finally {
                        if (!handedToPicker) {
                            completed.close();
                        }
                    }
                    finishDownload(session, scriptId, id, reply, responseBody);
                });
            } catch (Exception failure) {
                if (download != null) download.close();
                if (!cancel.cancelled) log.failure(ModuleLog.Source.SCRIPT, scriptId + ":download", "GM 下载传输失败",
                        ModuleLog.scriptName(entry.script.name) + "\n请求地址　" + (blob ? "本地数据" : ModuleLog.safeUrl(address)), failure);
                try { reply.put("error", String.valueOf(failure.getMessage()))
                        .put("timeout", failure instanceof java.net.SocketTimeoutException); } catch (Exception ignored) { }
                main.post(() -> {
                    if (session.transfers.requests.get(scriptId + ":" + id) != cancel || cancel.cancelled) return;
                    finishDownload(session, scriptId, id, reply, responseBody);
                });
            }
        });
    }

    void failed(Instance session, String scriptId, String id) {
        String key = scriptId + ":" + id;
        ScriptNetwork.Cancellation cancel = session.transfers.requests.remove(key);
        if (cancel != null) cancel.abort();
        session.transfers.downloads.remove(key);
        session.transfers.responses.remove(key);
    }

    void abort(Instance session, String scriptId, JSONObject data) throws Exception {
        String target = scriptId + ":" + data.getString("id");
        session.transfers.downloads.remove(target);
        ScriptNetwork.Cancellation cancel = session.transfers.requests.remove(target);
        if (cancel != null) cancel.abort();
    }

    void suspend(Instance instance) {
        for (Map.Entry<String, ScriptNetwork.Cancellation> request : instance.transfers.requests.entrySet()) {
            request.getValue().abort();
            try { instance.replies.add(new JSONObject().put("id", request.getKey().split(":", 2)[1])
                    .put("error", "页面已离开，请求已取消")); } catch (Exception ignored) { }
        }
        instance.transfers.requests.clear(); instance.transfers.downloads.clear(); instance.transfers.responses.clear();
    }

    void stop(Instance instance) {
        for (ScriptNetwork.Cancellation request : instance.transfers.requests.values()) request.abort();
        instance.transfers.requests.clear(); instance.transfers.downloads.clear(); instance.transfers.responses.clear();
    }

    void drain(Instance instance) throws Exception {
        instance.transfers.requests.entrySet().removeIf(item -> {
            if (engine.authorized(instance, item.getKey().split(":", 2)[0]) != null) return false;
            item.getValue().abort();
            try { instance.replies.add(new JSONObject().put("id", item.getKey().split(":", 2)[1])
                    .put("error", "脚本已停用、修改或删除")); } catch (Exception ignored) { }
            return true;
        });
        instance.transfers.downloads.keySet().removeIf(key -> !instance.transfers.requests.containsKey(key));
        drainResponses(instance);
    }
    private ScriptNetwork.CookieAccess networkCookies(Instance session, String scriptId,
            ScriptNetwork.Cancellation cancel, boolean anonymous) {
        if (anonymous) return null;
        int epoch = session.epoch;
        String cookieSite = !ScriptRequestCookies.sameSite(session.parent.url, session.url) ? "" : session.url;
        return new ScriptNetworkCookies(cookies, session::contents, cookieSite, address -> {
            if (session.epoch != epoch) throw new IllegalStateException("来源文档已变化");
            ScriptStore.Entry entry = engine.authorized(session, scriptId);
            if (entry == null || !ScriptNetwork.allowed(entry.script, session.url, address))
                throw new IllegalStateException("脚本或网络目标未授权");
        }, cancel);
    }

    private static JSONObject xhrResponse(ScriptNetwork.Response result, String overrideMime) throws Exception {
        JSONObject response = new JSONObject().put("status", result.status).put("statusText", result.statusText)
                .put("bodyStream", true)
                .put("responseHeaders", result.headers).put("finalUrl", result.url)
                .put("loaded", result.loaded).put("total", Math.max(0, result.total)).put("lengthComputable", result.total >= 0)
                .put("mime", overrideMime.isEmpty() ? result.mime : overrideMime);
        return response;
    }

    private void submitNetwork(Instance session, String script, String id, ScriptNetwork.Cancellation cancel,
                               int timeout, Runnable transfer) {
        String key = script + ":" + id;
        if (timeout > 0) cancel.deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeout);
        Runnable expired = () -> {
            if (!session.transfers.requests.remove(key, cancel)) return;
            session.transfers.downloads.remove(key); session.transfers.responses.remove(key);
            cancel.abort();
            try { engine.enqueueReply(session, new JSONObject().put("id", id).put("timeout", true).put("error", "请求超时")); }
            catch (org.json.JSONException ignored) { }
        };
        class Queued implements Runnable {
            final Runnable expire = () -> { if (network.remove(this)) expired.run(); };
            @Override public void run() {
                cancel.dequeue = null;
                if (timeout > 0) main.removeCallbacks(expire);
                if (cancel.cancelled) return;
                if (timeout > 0 && System.nanoTime() >= cancel.deadline) main.post(expired);
                else transfer.run();
            }
        }
        Queued queued = new Queued();
        cancel.dequeue = () -> { network.remove(queued); main.removeCallbacks(queued.expire); };
        if (timeout > 0) main.postDelayed(queued.expire, timeout);
        network.execute(queued);
    }

    private static int requestTimeout(JSONObject data) throws Exception {
        double value = data.optDouble("timeout", 0);
        if (!Double.isFinite(value) || value < 0 || value > Integer.MAX_VALUE || value != (long) value)
            throw new IllegalArgumentException("无效的请求超时");
        return value == 0 ? -1 : (int) value;
    }

    private void drainResponses(Instance session) throws Exception {
        java.util.Iterator<Map.Entry<String, NetworkResponse>> iterator = session.transfers.responses.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, NetworkResponse> item = iterator.next(); NetworkResponse work = item.getValue();
            if (work.cancel.cancelled || !session.transfers.requests.containsKey(item.getKey()) || engine.authorized(session, work.script) == null) {
                work.cancel.abort(); iterator.remove(); continue;
            }
            String event = work.download ? "downloadData" : "xhrData";
            if (session.replies.stream().anyMatch(reply -> work.id.equals(reply.optString("id")) && event.equals(reply.optString("event")))) continue;
            if (!work.headersQueued && work.stream.failure == null) continue;
            // Observe completion before polling: completion may enqueue its last chunk.
            boolean complete = work.stream.done;
            byte[] chunk = work.stream.poll();
            if (chunk != null) {
                session.replies.add(new JSONObject().put("id", work.id).put("event", event).put("more", true).put("offset", work.offset)
                        .put("base64", java.util.Base64.getEncoder().encodeToString(chunk)));
                work.offset += chunk.length;
            } else if (complete && (!work.download || work.completion != null)) {
                JSONObject reply = work.download ? work.completion.put("streamed", true) : new JSONObject().put("id", work.id);
                if (work.stream.failure != null) reply.put("error", String.valueOf(work.stream.failure.getMessage()))
                        .put("timeout", work.stream.failure instanceof java.net.SocketTimeoutException);
                else if (!work.download) reply.put("result", xhrResponse(work.stream.result, work.mime)).put("streamed", true);
                session.transfers.requests.remove(item.getKey()); iterator.remove(); session.replies.add(reply);
            }
        }
    }

    private void finishDownload(Instance session, String script, String id, JSONObject reply, NetworkResponse body) {
        String key = script + ":" + id;
        session.transfers.downloads.remove(key);
        // Picker cancellation aborts the stream as well. Deliver its terminal result directly,
        // before the response drainer discards cancelled work.
        if (reply.has("error")) {
            session.transfers.responses.remove(key); session.transfers.requests.remove(key); engine.enqueueReply(session, reply);
        } else if (body != null) { body.completion = reply; engine.wakePumpNow(session); }
        else { session.transfers.requests.remove(key); engine.enqueueReply(session, reply); }
    }

    private void downloadResult(JSONObject reply, JSONObject outcome, String script, String name, String uri) throws Exception {
        reply.put("result", outcome.put("url", uri));
        log.diagnostic(ModuleLog.Source.SCRIPT, "GM 下载 · " + ModuleLog.scriptName(script), "已保存",
                "文件　" + ModuleLog.scriptName(name) + "\n大小　" + outcome.optLong("loaded") + " bytes");
        if (engine.downloadObserver != null) try { engine.downloadObserver.accept(name, uri); }
        catch (RuntimeException ignored) { }
    }
}
