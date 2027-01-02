package io.github.chromix.core;

import android.net.Credentials;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Process;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** One persistent, process-authenticated CDP connection. Never opens a TCP port. */
public final class CdpClient implements AutoCloseable {
    public static final class CommandTimeoutException extends IOException {
        CommandTimeoutException(String reason) { super(reason); }
    }

    private static volatile boolean tabListingStarted;
    private static final Map<Integer, Object> staleProxies = new ConcurrentHashMap<>();

    /** Called only for a newly thawed tab. An earlier /json/list may have cached its empty proxy. */
    public static Runnable markThawedTab(int tabId) {
        if (!tabListingStarted || tabId < 0) return null;
        Object token = new Object();
        staleProxies.put(tabId, token);
        return () -> staleProxies.remove(tabId, token);
    }

    private LocalSocket socket;
    private DevToolsWire wire;
    private volatile boolean closed;
    public boolean isClosed() { return closed; }
    private static final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "Userscript-CDP-timeout"); thread.setDaemon(true); return thread;
    });

    private final ExecutorService writes = ReloadWorkers.connectionWriter();
    private final AtomicInteger sequence = new AtomicInteger();
    private record Pending(String session, CompletableFuture<JSONObject> result) {}
    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();
    private final Consumer<JSONObject> events;
    private final Consumer<String> disconnected;
    private volatile String closeReason;
    private volatile String closeFields = "cause=unknown";

    /** The first close wins, including when a pending command fails before the read callback. */
    public String closeFields() { return closeFields; }
    private volatile boolean needsTargetRecheck;
    private CdpPrerender prerender;

    static void schedule(Runnable task, long delayMs) {
        deadlines.schedule(task, delayMs, TimeUnit.MILLISECONDS);
    }

    public void watchPrerenders(Executor worker, boolean early, CdpPrerender.Listener listener) {
        worker.execute(() -> {
            if (closed) return;
            CdpPrerender observer = CdpPrerender.watch(this, early, listener);
            synchronized (this) {
                if (!closed && prerender == null) { prerender = observer; return; }
            }
            if (observer != null) observer.close();
        });
    }

    public static CdpClient target(String id, Consumer<JSONObject> events, Consumer<String> disconnected) throws Exception {
        if (!CdpPrerender.validId(id)) throw new IOException("Invalid CDP target");
        return new CdpClient(id, events, disconnected);
    }

    private CdpClient(String id, Consumer<JSONObject> events, Consumer<String> disconnected) throws Exception {
        this.events = events;
        this.disconnected = disconnected;
        try {
            wire = connect();
            wire.upgrade("/devtools/page/" + id);
            socket.setSoTimeout(0);
            Thread reader = ReloadWorkers.thread(this::read, "Chrome-CDP-target");
            reader.setDaemon(true);
            reader.start();
        } catch (Exception failure) { close(); throw failure; }
    }

    CdpClient(DevToolsWire wire) {
        this.wire = wire;
        events = ignored -> {};
        disconnected = ignored -> {};
    }

    public CdpClient(int tabId, Consumer<JSONObject> events, Consumer<String> disconnected) throws Exception {
        this.events = events; this.disconnected = disconnected;
        try {
            wire = connect();
            // Chrome can cache a proxy before the first /json/list response reaches us.
            tabListingStarted = true;
            JSONArray targets = new JSONArray(wire.targets());
            boolean found = false;
            for (int i = 0; i < targets.length(); i++) {
                JSONObject target = targets.getJSONObject(i);
                if (target.optString("id").equals(String.valueOf(tabId)) && target.optString("type").equals("page")) found = true;
            }
            closeSocket();
            if (!found) throw new IOException("当前标签页的脚本预注册入口不可用");
            String path = "/devtools/page/" + tabId;
            rebindIfThawed(tabId, path);
            wire = connect(); wire.upgrade(path);
            socket.setSoTimeout(0);
            Thread reader = ReloadWorkers.thread(this::read, "Userscript-CDP-" + tabId); reader.setDaemon(true); reader.start();
        } catch (Exception failure) { close(); throw failure; }
    }

    public static CdpClient browser(Consumer<JSONObject> events, Consumer<String> disconnected) throws Exception {
        return new CdpClient(events, disconnected);
    }

    private CdpClient(Consumer<JSONObject> events, Consumer<String> disconnected) throws Exception {
        this.events = events;
        this.disconnected = disconnected;
        try {
            JSONObject version = new JSONObject(connect().version());
            String path = java.net.URI.create(version.getString("webSocketDebuggerUrl")).getRawPath();
            closeSocket();
            if (path == null || !path.matches("/devtools/browser(?:/[A-Za-z0-9-]+)?"))
                throw new IOException("浏览器调试入口不可用");
            wire = connect();
            wire.upgrade(path);
            socket.setSoTimeout(0);
            Thread reader = ReloadWorkers.thread(this::read, "Adblock-browser");
            reader.setDaemon(true);
            reader.start();
        } catch (Exception failure) { close(); throw failure; }
    }

    private void rebindIfThawed(int tabId, String path) throws IOException {
        Object token = staleProxies.get(tabId);
        if (token == null) return;
        // Both clients must wait for the last temporary client to detach. Chromium's
        // TabProxyDelegate can then materialize the agent for the restored WebContents.
        synchronized (token) {
            if (staleProxies.get(tabId) != token) return;
            try {
                DevToolsWire temporary = connect();
                socket.setSoTimeout(300);
                temporary.upgrade(path);
                socket.shutdownOutput();
                socket.setSoTimeout(80);
                socket.getInputStream().read();
            } catch (IOException ignored) {
                // A reset or timeout must not prevent the regular connection attempt.
            } finally {
                closeSocket();
                staleProxies.remove(tabId, token);
            }
        }
    }

    private DevToolsWire connect() throws IOException {
        long attempt = CdpServiceCoordinator.attempt();
        IOException lastFailure = null;
        String first = null, last = null;
        for (String name : new String[]{"chrome_devtools_remote_" + Process.myPid(), "chrome_devtools_remote"}) {
            String stage = "建立本地连接";
            try {
                socket = new LocalSocket();
                socket.connect(new LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT));
                stage = "配置本地连接";
                socket.setSoTimeout(5000);
                stage = "校验服务归属";
                Credentials peer = socket.getPeerCredentials();
                if (peer == null || peer.getPid() != Process.myPid() || peer.getUid() != Process.myUid()) {
                    stage = "调试服务不属于当前 Chrome";
                    throw new IOException(stage);
                }
                stage = "打开调试数据流";
                DevToolsWire connected = new DevToolsWire(new BufferedInputStream(socket.getInputStream()), socket.getOutputStream());
                CdpServiceCoordinator.signal();
                return connected;
            } catch (IOException failure) {
                closeSocket();
                lastFailure = failure;
                last = stage + " · " + CdpErrors.systemError(failure);
                if (first == null) first = last;
            }
        }
        CdpServiceCoordinator.unavailable(attempt);
        throw new CdpErrors.ServiceUnavailableException(first, last, lastFailure);
    }

    public static boolean reloadTab(int tabId) {
        if (tabId < 0) return false;
        try (CdpClient client = new CdpClient(tabId, ignored -> {}, ignored -> {})) {
            client.command("Page.reload", new JSONObject());
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public CdpScriptRegistry scripts(String session) {
        return new CdpScriptRegistry(this, session);
    }

    public JSONObject command(String method, JSONObject params) throws Exception {
        return command("", method, params);
    }

    public JSONObject command(String sessionId, String method, JSONObject params) throws Exception {
        return commandAsync(sessionId, method, params, 10000, sessionId.isEmpty()).get(11, TimeUnit.SECONDS);
    }

    /** Responses are resolved by the reader; event handlers must dispatch without waiting here. */
    public CompletableFuture<JSONObject> commandAsync(String method, JSONObject params, long timeoutMs) {
        return commandAsync(method, params, timeoutMs, true);
    }

    public CompletableFuture<JSONObject> commandAsync(String method, JSONObject params, long timeoutMs, boolean closeOnTimeout) {
        return commandAsync("", method, params, timeoutMs, closeOnTimeout);
    }

    public CompletableFuture<JSONObject> commandAsync(String sessionId, String method, JSONObject params, long timeoutMs, boolean closeOnTimeout) {
        return commandAsync(sessionId, method, params, timeoutMs, closeOnTimeout, null);
    }

    /** onWritten runs on the writer after the complete message has been sent. */
    public CompletableFuture<JSONObject> commandAsync(String sessionId, String method, JSONObject params,
            long timeoutMs, boolean closeOnTimeout, Runnable onWritten) {
        CompletableFuture<JSONObject> result = new CompletableFuture<>();
        Pending request = new Pending(sessionId, result);
        int id;
        synchronized (this) {
            if (closed) { result.completeExceptionally(new IOException(closeReason)); return result; }
            id = sequence.incrementAndGet();
            pending.put(id, request);
        }
        ScheduledFuture<?> deadline = deadlines.schedule(() -> {
            // The reader claims the same entry before delivering its response.
            if (!pending.remove(id, request) || result.isDone()) return;
            String reason = method + " 等待 Chrome 确认超时";
            if (closeOnTimeout) closeWithReason(reason, "cause=command_timeout" + DiagnosticTimeline.command(method), false);
            result.completeExceptionally(new CommandTimeoutException(reason));
        }, timeoutMs, TimeUnit.MILLISECONDS);
        result.whenComplete((value, failure) -> { deadline.cancel(false); pending.remove(id, request); });
        try {
            writes.execute(() -> {
                if (closed || result.isDone()) return;
                byte[] bytes;
                try {
                    bytes = DevToolsWire.encodeCommand(id, method, params, sessionId);
                } catch (Exception failure) {
                    if (pending.remove(id, request)) result.completeExceptionally(failure);
                    return;
                }
                try {
                    // Encoding and waiting for a pong write can both outlive the command.
                    synchronized (wire) {
                        if (closed || result.isDone() || pending.get(id) != request) return;
                        wire.sendLarge(bytes);
                    }
                } catch (Exception failure) {
                    closeWithReason(method + " 写入失败\n" + CdpErrors.diagnostic(failure),
                            "cause=write" + DiagnosticTimeline.command(method) + " " + CdpErrors.fields(failure), false);
                    return;
                }
                if (onWritten != null) onWritten.run();
            });
        } catch (RejectedExecutionException failure) { result.completeExceptionally(new IOException(closeReason, failure)); }
        return result;
    }

    public boolean needsTargetRecheck() { return needsTargetRecheck; }

    void read() {
        String reason = "Chrome 调试连接已关闭";
        String fields = "cause=unknown";
        boolean recheckTarget = false;
        try {
            while (!closed) {
                JSONObject message = new JSONObject(wire.receive());
                if (message.has("id")) {
                    Object id = message.opt("id");
                    if (!(id instanceof Integer)) throw new IOException("Invalid CDP response ID");
                    Pending request = pending.remove(id);
                    if (request == null) continue;
                    CompletableFuture<JSONObject> result = request.result();
                    JSONObject error = message.optJSONObject("error");
                    JSONObject value = message.optJSONObject("result");
                    if (!request.session().equals(message.optString("sessionId", ""))
                            || message.has("error") == message.has("result")
                            || (error == null && value == null)) {
                        result.completeExceptionally(new IOException("Invalid CDP response"));
                    } else if (error != null) {
                        result.completeExceptionally(new CdpErrors.ProtocolException(
                                error.optInt("code"), error.optString("message")));
                    } else result.complete(value);
                } else if ("Inspector.detached".equals(message.optString("method")) && !message.has("sessionId")) {
                    reason = "Chrome 已分离此标签页的调试连接";
                    JSONObject params = message.optJSONObject("params");
                    String detail = params == null ? "" : params.optString("reason");
                    fields = switch (detail) {
                        case "target_closed" -> "cause=target_closed";
                        case "Render process gone." -> "cause=renderer_gone";
                        case "replaced_with_devtools" -> "cause=replaced";
                        default -> "cause=detached";
                    };
                    recheckTarget = "target_closed".equals(detail) || "Render process gone.".equals(detail);
                    if (recheckTarget || "replaced_with_devtools".equals(detail)) reason += "（" + detail + "）";
                    break;
                } else events.accept(message);
            }
        } catch (EOFException eof) {
            fields = "cause=eof";
            reason = "Chrome 已结束此标签页的调试连接";
        } catch (IOException failure) {
            fields = "cause=read " + CdpErrors.fields(failure);
            reason = "读取调试连接失败\n" + CdpErrors.diagnostic(failure);
        } catch (Exception failure) {
            fields = "cause=message " + CdpErrors.fields(failure);
            reason = "调试消息处理失败\n" + CdpErrors.diagnostic(failure);
        } finally {
            closeWithReason(reason, fields, recheckTarget);
            disconnected.accept(closeReason);
        }
    }

    private void closeSocket() {
        if (socket == null) return;
        try { socket.shutdownInput(); } catch (IOException ignored) { }
        try { socket.shutdownOutput(); } catch (IOException ignored) { }
        try { socket.close(); } catch (IOException ignored) { }
        socket = null;
    }
    @Override public void close() { closeWithReason("调试连接已关闭"); }
    public void close(String reason) { closeWithReason(reason == null || reason.isEmpty() ? "调试连接已关闭" : reason); }

    public void sessionsDetached(java.util.Set<String> sessions) {
        pending.forEach((id, request) -> {
            if (!request.session().isEmpty() && sessions.contains(request.session()) && pending.remove(id, request))
                request.result().completeExceptionally(new CdpErrors.SessionDetachedException());
        });
    }

    private void closeWithReason(String reason) { closeWithReason(reason, "cause=local_close", false); }

    private void closeWithReason(String reason, String fields, boolean recheckTarget) {
        java.util.List<Pending> outstanding = new java.util.ArrayList<>();
        synchronized (this) {
            if (closed) return;
            closeReason = reason;
            closeFields = fields;
            needsTargetRecheck = recheckTarget;
            closed = true;
            pending.forEach((id, request) -> {
                if (pending.remove(id, request)) outstanding.add(request);
            });
        }
        closeSocket();
        writes.shutdownNow();
        if (prerender != null) prerender.close();
        for (Pending request : outstanding) request.result().completeExceptionally(new IOException(reason));
    }
}
