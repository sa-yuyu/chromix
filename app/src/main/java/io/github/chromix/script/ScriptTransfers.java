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
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** One network queue per engine. Only the main thread mutates per-instance transfer state. */
final class ScriptTransfers {
    private static final int ACTIVE_LIMIT = 8;
    private static final int WAITING_LIMIT = 64 - ACTIVE_LIMIT;
    private record Waiting(String script, String id, JSONObject data, boolean download, long deadline, int chars) {}

    static final class State {
        boolean useCdp;
        private final Map<String, Waiting> waiting = new LinkedHashMap<>();
        private final Map<String, ScriptNetwork.Cancellation> requests = new HashMap<>();
        private final Map<String, NetworkResponse> responses = new HashMap<>();
        // Renderer IDs are strictly increasing within an instance and never leave this map.
        private final Map<String, ScriptTrace.Transfer> traces = new HashMap<>();

        void begin(String id, ScriptTrace trace, boolean download) {
            if (trace != null) traces.put(id, new ScriptTrace.Transfer(trace, download));
        }

        void reply(String id, Throwable failure, boolean timeout) {
            ScriptTrace.Transfer trace = traces.get(id);
            if (trace == null) return;
            if (failure != null || timeout) trace.failure(timeout, failure);
            trace.reply();
        }

        void stalled() {
            for (ScriptTrace.Transfer trace : traces.values()) trace.stalled();
        }

        void acknowledge(java.util.List<JSONObject> delivered) {
            if (traces.isEmpty()) return;
            for (JSONObject item : delivered) {
                if (!item.optBoolean("more")) finish(item.optString("id"), "ack");
            }
        }

        void finish(String id, String reason) {
            ScriptTrace.Transfer trace = traces.remove(id);
            if (trace != null) trace.finish(reason);
        }

        void cancelAll(String reason) {
            for (ScriptTrace.Transfer trace : traces.values()) trace.finish(reason);
            traces.clear();
        }

        boolean busy() { return !requests.isEmpty() || !waiting.isEmpty(); }
        boolean ready() { return responses.values().stream().anyMatch(NetworkResponse::ready); }
        int waitingChars() { return waiting.values().stream().mapToInt(Waiting::chars).sum(); }
    }

    private final ScriptEngine engine;
    private final Handler main;
    private final Context context;
    private final ModuleLog log;
    private final ScriptCookies cookies;
    private final java.util.concurrent.ThreadPoolExecutor network = new java.util.concurrent.ThreadPoolExecutor(
            3, 3, 0, TimeUnit.MILLISECONDS, new java.util.concurrent.LinkedBlockingQueue<>(), ReloadWorkers.named("Script-network"));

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
        if (!network.awaitTermination(5, TimeUnit.SECONDS)) {
            android.util.Log.w("Chromix", "Network cleanup delayed");
            network.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
        }
    }

    private static final class NetworkResponse {
        final String script, id, mime;
        final ScriptNetwork.Cancellation cancel;
        final ScriptResponseStream stream;
        long offset;
        boolean headersQueued;
        NetworkResponse(String script, String id, String mime, ScriptNetwork.Cancellation cancel, int timeout, Runnable onReady) {
            this.script = script; this.id = id; this.mime = mime; this.cancel = cancel;
            stream = new ScriptResponseStream(cancel, timeout, onReady);
        }
        boolean ready() {
            return !cancel.cancelled && (headersQueued || stream.failure != null)
                    && stream.ready();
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

    private ScriptUpload.Reader blobReader(Instance session, String scriptId, String id, ScriptNetwork.Cancellation cancel) {
        String key = scriptId + ":" + id;
        int epoch = session.epoch;
        return (offset, count, reply) -> {
            if (!main.post(() -> {
                if (cancel.cancelled || session.epoch != epoch || session.transfers.requests.get(key) != cancel
                        || engine.authorized(session, scriptId) == null) {
                    reply.accept(null);
                    return;
                }
                JSONArray args = new JSONArray().put(session.token).put(scriptId).put(id).put(offset).put(count);
                engine.evaluateBridge(session, "readUpload", args, false, result -> {
                    boolean current = session.epoch == epoch && session.transfers.requests.get(key) == cancel
                            && !cancel.cancelled && engine.authorized(session, scriptId) != null;
                    reply.accept(current && result instanceof String value ? value : null);
                });
            })) reply.accept(null);
        };
    }

    private ScriptUpload requestBody(Instance session, String scriptId, String id, JSONObject data,
                                     ScriptNetwork.Cancellation cancel) throws Exception {
        if (data.has("uploadSize")) {
            long size = data.getLong("uploadSize");
            if (size != data.getDouble("uploadSize") || data.has("body") || data.has("data")
                    || data.has("streamSize") || data.has("base64")) throw new IllegalArgumentException("无效的分块请求");
            return ScriptUpload.streamed(size, blobReader(session, scriptId, id, cancel));
        }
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
        return ScriptUpload.of(body);
    }

    private static int available(Instance instance) {
        return ACTIVE_LIMIT - ScriptEngine.documentCount(instance, child -> child.transfers.requests.size());
    }

    // Reserve an active slot before allocating the decoded body, response stream or file.
    // The owning instance's normal bridge pump drains its FIFO and checks deadlines.
    void submit(Instance instance, ScriptStore.Entry entry, String id, JSONObject data, boolean download) throws Exception {
        instance.transfers.begin(id, instance.trace(), download);
        if (instance.transfers.waiting.isEmpty() && available(instance) > 0) {
            start(instance, entry, id, data, download);
            return;
        }
        if (ScriptEngine.documentCount(instance, child -> child.transfers.waiting.size()) >= WAITING_LIMIT)
            throw new IllegalArgumentException("等待中的请求过多");
        int chars = requestChars(data);
        if (chars > ScriptBridgeWire.MAX_TRANSFER_CHARS - ScriptEngine.documentCount(instance, child -> child.transfers.waitingChars()))
            throw new IllegalArgumentException("等待中的请求数据过大");
        int timeout = requestTimeout(data);
        long deadline = timeout > 0 ? System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout) : 0;
        ScriptTrace.Transfer trace = instance.transfers.traces.get(id);
        if (trace != null) trace.queued();
        instance.transfers.waiting.put(entry.id + ":" + id, new Waiting(entry.id, id, data, download, deadline, chars));
    }

    // The wire contains scalar fields and a flat header map. Avoid stringifying large bodies on the UI thread.
    private static int requestChars(JSONObject data) throws Exception {
        long size = data.optLong("uploadSize", 0);
        if (size < 0 || size > ScriptBridgeWire.MAX_BODY_BYTES) throw new IllegalArgumentException("无效的请求体大小");
        int chars = (int) ((size + 2) / 3 * 4);
        for (java.util.Iterator<String> keys = data.keys(); keys.hasNext();) {
            String key = keys.next();
            Object value = data.get(key);
            chars += key.length();
            if (value instanceof String text) chars += text.length();
            else if (value instanceof JSONObject headers && key.equals("headers")) {
                for (var names = headers.keys(); names.hasNext();) {
                    String name = names.next();
                    if (!(headers.get(name) instanceof String field)) throw new IllegalArgumentException("无效的请求头");
                    chars += name.length() + field.length();
                }
            } else if (!(value instanceof Number || value instanceof Boolean)) throw new IllegalArgumentException("无效的请求参数");
        }
        return chars;
    }

    private void start(Instance instance, ScriptStore.Entry entry, String id, JSONObject data, boolean download) throws Exception {
        if (download) download(instance, entry, id, data, new JSONObject().put("id", id));
        else xhr(instance, entry, id, data);
    }

    private void drainWaiting(Instance instance) throws Exception {
        int slots = available(instance);
        // A burst typically belongs to one script. Recheck its scope once per pump,
        // never retaining an authorization decision across callbacks.
        String lastScript = null;
        ScriptStore.Entry entry = null;
        var iterator = instance.transfers.waiting.values().iterator();
        while (iterator.hasNext()) {
            Waiting item = iterator.next();
            if (!item.script.equals(lastScript)) {
                lastScript = item.script;
                entry = engine.authorized(instance, item.script);
            }
            long remaining = item.deadline - System.nanoTime();
            boolean expired = item.deadline != 0 && remaining <= 0;
            if (entry != null && !expired && slots <= 0) continue;
            iterator.remove();
            if (entry == null || expired) {
                if (expired) instance.transfers.reply(item.id, null, true);
                else instance.transfers.finish(item.id, "revoked");
                instance.replies.add(new JSONObject().put("id", item.id).put("timeout", expired)
                        .put("error", expired ? "请求超时" : "脚本已停用、修改或删除"));
                continue;
            }
            try {
                if (item.deadline != 0) item.data.put("timeout", TimeUnit.NANOSECONDS.toMillis(remaining - 1) + 1);
                start(instance, entry, item.id, item.data, item.download);
                slots--;
            } catch (Exception failure) {
                failed(instance, item.script, item.id, failure);
                instance.replies.add(new JSONObject().put("id", item.id).put("error",
                        failure.getMessage() == null ? "请求失败" : failure.getMessage()));
            }
        }
    }

    private void enableBinary(Instance session, String script, String id, ScriptNetwork.Cancellation cancel) {
        int number;
        try { number = Integer.parseInt(id); } catch (NumberFormatException invalid) { return; }
        if (number <= 0 || session.earlyHandle == null || !id.equals(Integer.toString(number))) return;
        int epoch = session.epoch;
        String key = script + ":" + id;
        cancel.binary = new ScriptPortTransfer(number,
                () -> !cancel.cancelled && session.active(epoch) && session.transfers.requests.get(key) == cancel
                        && engine.authorized(session, script) != null,
                ScriptBodyPort.dispatcher(session, engine, main), cancel);
    }

    private void xhr(Instance session, ScriptStore.Entry entry, String id, JSONObject data) throws Exception {
        String scriptId = entry.id;
        Map<String, String> headers = new HashMap<>();
        JSONObject input = data.getJSONObject("headers");
        for (java.util.Iterator<String> keys = input.keys(); keys.hasNext();) {
            String name = keys.next(); headers.put(name, input.getString(name));
        }
        if (data.optBoolean("anonymous")) headers.keySet().removeIf(name -> name.equalsIgnoreCase("Cookie") || name.equalsIgnoreCase("Cookie2"));
        String address = data.getString("url"), method = data.getString("method");
        String overrideMime = data.optString("overrideMimeType");
        if (overrideMime.length() > 256 || overrideMime.contains("\r") || overrideMime.contains("\n")) throw new IllegalArgumentException("无效的 MIME 类型");
        ScriptNetwork.Authentication authentication = data.has("user") || data.has("password")
                ? new ScriptNetwork.Authentication(data.optString("user"), data.optString("password")) : null;
        boolean upload = data.optBoolean("upload");
        int timeout = requestTimeout(data);
        ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation();
        ScriptUpload body = requestBody(session, scriptId, id, data, cancel);
        enableBinary(session, scriptId, id, cancel);
        session.transfers.requests.put(scriptId + ":" + id, cancel);
        NetworkResponse transfer = new NetworkResponse(scriptId, id, overrideMime, cancel, timeout, streamWaker(session));
        session.transfers.responses.put(scriptId + ":" + id, transfer);
        boolean local = ScriptDataUrl.isData(address);
        long logTicket = local || !session.transfers.traces.containsKey(id) ? 0 : log.networkTicket();
        ScriptNetwork.CookieAccess cookieAccess = networkCookies(session, scriptId, cancel, local || data.optBoolean("anonymous"));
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
                    if (result.total <= 192 * 1024) cancel.binary = null;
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
                        64L * 1024 * 1024, observer, authentication, cookieAccess);
                transfer.stream.complete(result);
                if (logTicket != 0 && !cancel.cancelled) log.networkResult(logTicket,
                        "GM 请求 · " + ModuleLog.scriptName(entry.script.name), result.status, address,
                        "请求地址　" + ModuleLog.safeOrigin(address) + "\n最终地址　" + ModuleLog.safeOrigin(result.url)
                                + "\n方法　" + method + "\n接收　" + result.loaded + " bytes\n耗时　"
                                + (android.os.SystemClock.elapsedRealtime() - started) + " ms");
            } catch (Exception failure) {
                if (!cancel.cancelled && logTicket != 0) {
                    String script = ModuleLog.scriptName(entry.script.name);
                    log.networkResult(logTicket, "GM 请求 · " + script, 0, address,
                            ModuleLog.failureDetails(failure));
                }
                transfer.stream.fail(failure instanceof java.io.UncheckedIOException io ? io.getCause() : failure);
            }
        });
    }

    private void download(Instance session, ScriptStore.Entry entry, String id, JSONObject data, JSONObject reply) throws Exception {
        String scriptId = entry.id;
        String name = ScriptDownload.filename(data.getString("name"));
        boolean saveAs = data.optBoolean("saveAs");
        Map<String, String> headers = new HashMap<>();
        JSONObject input = data.optJSONObject("headers");
        if (input != null) for (java.util.Iterator<String> keys = input.keys(); keys.hasNext();) {
            String key = keys.next(); headers.put(key, input.getString(key));
        }
        boolean blob = data.has("streamSize"), anonymous = data.optBoolean("anonymous");
        if (anonymous) headers.keySet().removeIf(key -> key.equalsIgnoreCase("Cookie") || key.equalsIgnoreCase("Cookie2"));
        ScriptNetwork.Authentication authentication = data.has("user") || data.has("password")
                ? new ScriptNetwork.Authentication(data.optString("user"), data.optString("password")) : null;
        String address = data.optString("url"), method = data.optString("method", "GET");
        if (data.has("base64") || blob && (data.has("uploadSize") || data.has("data") || data.has("body") || data.has("url")))
            throw new IllegalArgumentException("无效的下载来源");
        int timeout = requestTimeout(data);
        ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation();
        ScriptUpload body = blob ? null : requestBody(session, scriptId, id, data, cancel);
        long size = blob ? data.getLong("streamSize") : 0;
        if (blob) {
            if (data.getDouble("streamSize") != size) throw new IllegalArgumentException("无效的下载大小");
            ScriptDownload.checkSize(size);
        }
        ScriptUpload.Reader source = blob ? blobReader(session, scriptId, id, cancel) : null;
        if (size > 192 * 1024 || data.has("uploadSize")) enableBinary(session, scriptId, id, cancel);
        session.transfers.requests.put(scriptId + ":" + id, cancel);
        ScriptNetwork.CookieAccess cookieAccess = networkCookies(session, scriptId, cancel, blob || anonymous);
        submitNetwork(session, scriptId, id, cancel, timeout, () -> {
            ScriptDownload download = null;
            ScriptNetwork.Progress progress = new ScriptNetwork.Progress() {
                private long sequence;
                @Override public void update(long loaded, long total) {
                    if (!data.optBoolean("progress")) return;
                    long next = ++sequence;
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
                JSONObject outcome = new JSONObject();
                if (blob) outcome.put("name", name);
                try (java.io.OutputStream output = download.open()) {
                    if (blob) {
                        ScriptDownloadStream.transferTo(source, size, output, cancel, progress);
                        mime = data.optString("mime", "application/octet-stream");
                        outcome.put("loaded", size).put("total", size).put("lengthComputable", true);
                    } else {
                        ScriptNetwork.Response result = ScriptNetwork.download(address, method, headers, body,
                                timeout, url -> ScriptNetwork.allowed(entry.script, session.url, url), cancel,
                                output, Long.MAX_VALUE, progress, null, authentication, cookieAccess);
                        if (result.status < 200 || result.status >= 300) throw new ScriptNetwork.HttpStatusException(result.status);
                        mime = result.mime;
                        outcome.put("loaded", result.loaded).put("total", Math.max(0, result.total))
                                .put("lengthComputable", result.total >= 0).put("status", result.status).put("finalUrl", result.url)
                                .put("statusText", result.statusText).put("responseHeaders", result.headers);
                    }
                }
                cancel.check();
                ScriptDownload completed = download;
                String contentType = mime;
                postDownload(main, cancel, completed, () -> {
                    boolean handedToPicker = false;
                    try {
                        if (cancel.cancelled || session.transfers.requests.get(scriptId + ":" + id) != cancel) return;
                        ScriptTrace.Transfer trace = session.transfers.traces.get(id);
                        if (trace != null) trace.saving();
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
                                                if (aborted) session.transfers.finish(id, "picker");
                                                else if (trace != null) trace.failure(timedOut, null);
                                            } else downloadResult(reply, outcome, uri);
                                        } catch (Exception failure) {
                                            if (trace != null) trace.failure(false, failure);
                                            try { reply.put("error", String.valueOf(failure.getMessage())); } catch (Exception ignored) { }
                                        }
                                        finishDownload(session, scriptId, id, reply);
                                    });
                            handedToPicker = true;
                            engine.enqueueReply(session, new JSONObject().put("id", id).put("event", "downloadSaving").put("more", true));
                            return;
                        }
                        downloadResult(reply, outcome, completed.publish(contentType));
                    } catch (Exception failure) {
                        session.transfers.reply(id, failure, false);
                        try { reply.put("error", String.valueOf(failure.getMessage())); } catch (Exception ignored) { }
                    } finally {
                        if (!handedToPicker) {
                            completed.close();
                        }
                    }
                    finishDownload(session, scriptId, id, reply);
                });
            } catch (Exception failure) {
                if (download != null) download.close();
                try { reply.put("error", String.valueOf(failure.getMessage()))
                        .put("timeout", failure instanceof java.net.SocketTimeoutException); } catch (Exception ignored) { }
                main.post(() -> {
                    if (session.transfers.requests.get(scriptId + ":" + id) != cancel || cancel.cancelled) return;
                    session.transfers.reply(id, failure, failure instanceof java.net.SocketTimeoutException);
                    finishDownload(session, scriptId, id, reply);
                });
            }
        });
    }

    void failed(Instance session, String scriptId, String id, Exception failure) {
        session.transfers.reply(id, failure, false);
        String key = scriptId + ":" + id;
        ScriptNetwork.Cancellation cancel = session.transfers.requests.remove(key);
        if (cancel != null) cancel.abort();
        session.transfers.responses.remove(key);
    }

    void abort(Instance session, String scriptId, JSONObject data) throws Exception {
        String id = data.getString("id");
        String target = scriptId + ":" + id;
        if (session.transfers.waiting.remove(target) != null) {
            session.transfers.finish(id, "abort");
            return;
        }
        ScriptNetwork.Cancellation cancel = session.transfers.requests.remove(target);
        if (cancel != null) {
            session.transfers.finish(id, "abort");
            cancel.abort();
        }
    }

    void suspend(Instance instance) {
        instance.transfers.cancelAll("suspended");
        ScriptBodyPort.retire(instance);
        instance.transfers.useCdp = false;
        for (Waiting item : instance.transfers.waiting.values()) {
            try { instance.replies.add(new JSONObject().put("id", item.id).put("error", "页面已离开，请求已取消")); }
            catch (org.json.JSONException ignored) { }
        }
        instance.transfers.waiting.clear();
        for (Map.Entry<String, ScriptNetwork.Cancellation> request : instance.transfers.requests.entrySet()) {
            request.getValue().abort();
            try { instance.replies.add(new JSONObject().put("id", request.getKey().split(":", 2)[1])
                    .put("error", "页面已离开，请求已取消")); } catch (Exception ignored) { }
        }
        instance.transfers.requests.clear(); instance.transfers.responses.clear();
    }

    void stop(Instance instance) {
        instance.transfers.cancelAll("stopped");
        ScriptBodyPort.retire(instance);
        instance.transfers.waiting.clear();
        for (ScriptNetwork.Cancellation request : instance.transfers.requests.values()) request.abort();
        instance.transfers.requests.clear(); instance.transfers.responses.clear();
    }

    void drain(Instance instance) throws Exception {
        instance.transfers.requests.entrySet().removeIf(item -> {
            String[] key = item.getKey().split(":", 2);
            if (engine.authorized(instance, key[0]) != null) return false;
            instance.transfers.finish(key[1], "revoked");
            item.getValue().abort();
            try { instance.replies.add(new JSONObject().put("id", key[1])
                    .put("error", "脚本已停用、修改或删除")); } catch (Exception ignored) { }
            return true;
        });
        drainResponses(instance);
        if (!instance.transfers.waiting.isEmpty()) drainWaiting(instance);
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
        ScriptTrace.Transfer trace = session.transfers.traces.get(id);
        if (trace != null) {
            cancel.timing = trace.timing;
            trace.worker();
        }
        if (timeout > 0) cancel.deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        Runnable expired = () -> {
            if (!session.transfers.requests.remove(key, cancel)) return;
            session.transfers.responses.remove(key);
            session.transfers.reply(id, null, true);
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
                else {
                    if (trace != null) trace.transfer();
                    transfer.run();
                }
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
            String event = "xhrData";
            if (session.replies.stream().anyMatch(reply -> work.id.equals(reply.optString("id")) && event.equals(reply.optString("event")))) continue;
            if (!work.headersQueued && work.stream.failure == null) continue;
            // Observe completion before polling: completion may enqueue its last chunk.
            boolean complete = work.stream.done;
            byte[] chunk = work.stream.poll();
            if (chunk != null) {
                session.replies.add(new JSONObject().put("id", work.id).put("event", event).put("more", true).put("offset", work.offset)
                        .put("base64", java.util.Base64.getEncoder().encodeToString(chunk)));
                work.offset += chunk.length;
            } else if (complete) {
                JSONObject reply = new JSONObject().put("id", work.id);
                if (work.stream.failure != null) reply.put("error", String.valueOf(work.stream.failure.getMessage()))
                        .put("timeout", work.stream.failure instanceof java.net.SocketTimeoutException);
                else reply.put("result", xhrResponse(work.stream.result, work.mime)).put("streamed", true);
                session.transfers.reply(work.id, work.stream.failure, work.stream.failure instanceof java.net.SocketTimeoutException);
                session.transfers.requests.remove(item.getKey()); iterator.remove(); session.replies.add(reply);
            }
        }
    }

    private void finishDownload(Instance session, String script, String id, JSONObject reply) {
        String key = script + ":" + id;
        session.transfers.requests.remove(key);
        session.transfers.reply(id, null, false);
        engine.enqueueReply(session, reply);
    }

    private static void downloadResult(JSONObject reply, JSONObject outcome, String uri) throws Exception {
        if (!outcome.has("finalUrl")) outcome.put("url", uri);
        reply.put("result", outcome);
    }
}
