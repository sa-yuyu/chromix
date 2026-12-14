package io.github.chromix.selftest;

import io.github.chromix.core.SelfTestUrls;

import io.github.chromix.core.ReloadWorkers;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Ephemeral fixture server. It accepts no commands, file names or test results from HTTP. */
public final class SelfTestServer implements AutoCloseable {
    private final ServerSocket listener;
    public record Reply(int status, String type, String body, String headers) {}
    public interface Routes {
        void bind(String root);
        Reply response(String route, String target, Map<String, String> headers);
    }
    private final Routes routes;
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), runnable -> {
                Thread thread = ReloadWorkers.thread(runnable, "userscript-test-http"); thread.setDaemon(true); return thread;
            });
    public final String root, origin, path;
    public volatile boolean ready;
    private volatile boolean closed;

    public SelfTestServer() throws IOException { this(null); }

    public SelfTestServer(Routes routes) throws IOException {
        this.routes = routes;
        listener = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        path = SelfTestUrls.PREFIX + UUID.randomUUID() + "/";
        origin = "http://127.0.0.1:" + listener.getLocalPort(); root = origin + path;
        if (routes != null) routes.bind(root);
        Thread thread = ReloadWorkers.thread(this::accept, "userscript-test-listen");
        thread.setDaemon(true); thread.start();
    }

    public boolean owns(String address) {
        if (!SelfTestUrls.reserved(address)) return false;
        URI uri = URI.create(address);
        return uri.getRawAuthority().equals("127.0.0.1:" + listener.getLocalPort())
                && uri.getRawPath().startsWith(path);
    }

    private void accept() {
        while (!closed) {
            try {
                Socket socket = listener.accept(); sockets.add(socket);
                try { workers.execute(() -> serve(socket)); }
                catch (RejectedExecutionException full) { sockets.remove(socket); socket.close(); }
            } catch (IOException failure) { if (!closed) close(); }
        }
    }

    private static String line(InputStream input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int count = 0; count < 4096; count++) {
            int next = input.read(); if (next < 0) throw new EOFException();
            if (next == '\n') return bytes.toString(StandardCharsets.US_ASCII.name()).replace("\r", "");
            bytes.write(next);
        }
        throw new IOException("HTTP line too long");
    }

    private void serve(Socket socket) {
        try (socket) {
            socket.setSoTimeout(3000);
            InputStream input = new BufferedInputStream(socket.getInputStream());
            String[] request = line(input).split(" ");
            if (request.length != 3) return;
            Map<String, String> headers = new HashMap<>(); boolean ended = false;
            for (int i = 0; i < 32; i++) {
                String header = line(input); if (header.isEmpty()) { ended = true; break; }
                int colon = header.indexOf(':'); if (colon <= 0) return;
                String key = header.substring(0, colon).toLowerCase(Locale.ROOT);
                if (headers.put(key, header.substring(colon + 1).trim()) != null) return;
            }
            String host = headers.get("host"), localhost = "localhost:" + listener.getLocalPort();
            if (!ended || !(Objects.equals(host, "127.0.0.1:" + listener.getLocalPort()) || localhost.equals(host))
                    || headers.containsKey("transfer-encoding")) { reply(socket, 400, "text/plain", "Invalid request"); return; }
            String source = headers.get("origin");
            if (source != null && !source.equals(origin) && !source.equals("http://" + localhost)) {
                reply(socket, 403, "text/plain", "Origin rejected"); return;
            }
            String target = request[1].split("\\?", 2)[0];
            int length = Integer.parseInt(headers.getOrDefault("content-length", "0"));
            int bodyLimit = target.equals(path + "echo-large") ? 2 * 1024 * 1024 : 65536;
            if (length < 0 || length > bodyLimit) { reply(socket, 413, "text/plain", "Too large"); return; }
            byte[] body = new byte[length]; int offset = 0;
            while (offset < length) { int count = input.read(body, offset, length - offset); if (count < 0) return; offset += count; }
            if (!target.startsWith(path)) { reply(socket, 404, "text/plain", "Not found"); return; }
            String route = target.substring(path.length());
            if (routes != null) {
                if (!request[0].equals("GET") || length != 0) { reply(socket, 405, "text/plain", "Method rejected"); return; }
                Reply result = routes.response(route, request[1], headers);
                reply(socket, result.status(), result.type(), result.body(),
                        (route.equals("scriptlet-frame") || route.equals("filter-frame") || route.equals("churn-frame")),
                        false, result.headers());
                return;
            }
            if ("request-info".equals(route)) {
                reply(socket, 200, "application/json", new JSONObject(Map.of("method", request[0],
                        "headers", headers, "body", new String(body, StandardCharsets.UTF_8))).toString());
                return;
            }
            if (("echo".equals(route) || "echo-large".equals(route)) && (request[0].equals("POST") || request[0].equals("PATCH"))) {
                reply(socket, 200, "text/plain; charset=utf-8", new String(body, StandardCharsets.UTF_8)); return;
            }
            if (!request[0].equals("GET")) { reply(socket, 405, "text/plain", "Method rejected"); return; }
            switch (route) {
                case "warmup" -> reply(socket, 200, "text/html; charset=utf-8", page(true));
                case "history" -> reply(socket, 200, "text/html; charset=utf-8",
                        "<!doctype html><title>返回自动测试</title><script>setTimeout(()=>history.back(),350);</script>正在返回测试页…");
                case "tab" -> reply(socket, 200, "text/html; charset=utf-8", "<!doctype html><title>自动测试临时标签页</title>");
                case "csp" -> reply(socket, 200, "text/html; charset=utf-8",
                        "<!doctype html><html><head><meta charset=utf-8><title>CSP 自动测试</title>"
                        + "<script>document.documentElement.dataset.inlineRan='yes';</script>"
                        + "<script src=csp-site.js></script></head><body>CSP 自动测试</body></html>", true, true);
                case "csp-site.js" -> reply(socket, 200, "application/javascript",
                        "document.documentElement.dataset.pageSeen=String(globalThis.__selftestCsp_page===42);"
                        + "document.documentElement.dataset.autoSeen=String(globalThis.__selftestCsp_auto===42);"
                        + "document.documentElement.dataset.contentSeen=String(globalThis.__selftestCsp_content===42);"
                        + "document.documentElement.dataset.siteRan='yes';");
                case "suite" -> reply(socket, 200, "text/html; charset=utf-8", page(false));
                case "frame" -> reply(socket, 200, "text/html; charset=utf-8",
                        framePage("cross".equals(parameter(request[1], "case")), parameter(request[1], "generation")), true);
                case "body-gate" -> {
                    // Give the browser a parser pause after <body> for document-body diagnostics.
                    Thread.sleep(200);
                    reply(socket, 200, "application/javascript", "document.body.appendChild(document.createElement('span'));");
                }
                case "state" -> reply(socket, 200, "application/json", "{\"ready\":" + ready + "}");
                case "json" -> reply(socket, 200, "application/json", "{\"ok\":true,\"source\":\"builtin\"}");
                case "large-binary" -> pattern(socket, 1024 * 1024 + 3);
                case "large-download" -> pattern(socket, 33 * 1024 * 1024 + 1);
                case "xml" -> reply(socket, 200, "application/xml; charset=utf-8", "<root><value>中文</value></root>");
                case "invalid-json" -> reply(socket, 200, "application/json", "{broken");
                case "slow" -> {
                    Thread.sleep(2500);
                    reply(socket, 200, "text/plain", "slow response");
                }
                default -> reply(socket, 404, "text/plain", "Not found");
            }
        } catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); }
        catch (IOException | IllegalArgumentException ignored) { }
        finally { sockets.remove(socket); }
    }

    private static String parameter(String target, String name) {
        String query = URI.create(target).getRawQuery();
        if (query != null) for (String part : query.split("&")) {
            if (part.startsWith(name + "=")) return part.substring(name.length() + 1);
        }
        return "";
    }

    private String page(boolean warmup) {
        String generation = UUID.randomUUID().toString();
        String script = warmup ? "const since=Date.now();const timer=setInterval(async()=>{try{"
                + "const state=await(await fetch('state',{cache:'no-store'})).json();"
                + "if(state.ready||Date.now()-since>15000){clearInterval(timer);location.replace('suite');}"
                + "}catch(e){document.getElementById('status').textContent='测试服务已停止，请返回模块设置。';clearInterval(timer);}},300);"
                : "(()=>{for(const [owner,key] of [[Function.prototype,'toString'],"
                + "[EventTarget.prototype,'addEventListener'],[EventTarget.prototype,'removeEventListener'],"
                + "[Node.prototype,'insertBefore'],[Node.prototype,'removeChild']]){"
                + "const original=owner[key];owner[key]=function(...args){return Reflect.apply(original,this,args);};}})();"
                + "document.documentElement.dataset.earlySeen=String(globalThis.__selftestEarly===42);"
                + "globalThis.__selftestPage=41;document.documentElement.dataset.siteRan='yes';"
                + "setTimeout(()=>{const s=document.getElementById('status');if(!s.dataset.started)"
                + "s.textContent='尚未收到脚本运行结果，请返回模块设置查看失败原因。';},20000);";
        return "<!doctype html><html lang=zh-CN data-frame-generation=\"" + generation + "\"><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<title>用户脚本自动测试</title><style>:root{color-scheme:light dark}body{font:16px system-ui;margin:24px;line-height:1.6}"
                + "pre{white-space:pre-wrap;overflow-wrap:anywhere}p{opacity:.8}</style><script>" + script + "</script></head>"
                + "<body>" + (warmup ? "" : "<script src=body-gate></script>") + "<h2>用户脚本自动测试</h2><p id=status>" + (warmup ? "正在准备运行环境…" : "正在等待脚本注入…")
                + "</p><pre id=results></pre>" + (warmup ? "" : "<iframe title=同源框架 src=\"" + root + "frame?case=same&amp;generation=" + generation + "\"></iframe>"
                        + "<iframe title=跨源框架 src=\"" + root.replace("127.0.0.1", "localhost") + "frame?case=cross&amp;generation=" + generation + "\"></iframe>")
                + (warmup ? "" : "<iframe title=CSP框架 src=\"" + root + "csp\"></iframe>")
                + "<p>请保持此标签页在前台。完成后返回 Chrome 设置 → 模块设置 → 自动测试查看完整报告。</p></body></html>";
    }

    private String framePage(boolean nested, String generation) {
        // The generation is reflected only after validating the fixture's UUID-shaped value.
        if (!generation.matches("[0-9a-f-]{36}")) generation = "";
        return "<!doctype html><html><head><meta charset=utf-8><script>document.documentElement.dataset.siteRan='yes';</script></head><body>"
                + (nested ? "<iframe title=嵌套框架 src=\"" + root + "frame?case=nested&amp;generation=" + generation + "\"></iframe>" : "框架注入测试") + "</body></html>";
    }

    private static void reply(Socket socket, int status, String type, String body) throws IOException {
        reply(socket, status, type, body, false);
    }

    private static void reply(Socket socket, int status, String type, String body, boolean frame) throws IOException {
        reply(socket, status, type, body, frame, false);
    }

    private static void reply(Socket socket, int status, String type, String body, boolean frame, boolean strict) throws IOException {
        reply(socket, status, type, body, frame, strict, "");
    }

    private static void reply(Socket socket, int status, String type, String body, boolean frame, boolean strict, String extra) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + status + " Result\r\nContent-Type: " + type + "\r\nContent-Length: " + bytes.length
                + "\r\n" + extra + "Cache-Control: no-store\r\nConnection: close\r\nX-Content-Type-Options: nosniff\r\n"
                + "Referrer-Policy: no-referrer\r\nContent-Security-Policy: default-src 'self'; "
                + (strict ? "script-src 'self'; style-src 'none'; " : "script-src 'self' 'unsafe-inline' 'unsafe-eval'; style-src 'unsafe-inline'; ")
                + "connect-src 'self' blob: data:; frame-src http://localhost:* http://127.0.0.1:*; frame-ancestors "
                + (frame ? "http://localhost:* http://127.0.0.1:*" : "'none'") + "; base-uri 'none'\r\n\r\n";
        OutputStream output = socket.getOutputStream(); output.write(headers.getBytes(StandardCharsets.US_ASCII)); output.write(bytes); output.flush();
    }

    private static void pattern(Socket socket, int size) throws IOException {
        OutputStream output = socket.getOutputStream();
        output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: " + size
                + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        byte[] chunk = new byte[32768];
        for (int i = 0; i < chunk.length; i++) chunk[i] = (byte) (i * 31 + 7);
        for (int at = 0; at < size; at += chunk.length) output.write(chunk, 0, Math.min(chunk.length, size - at));
        output.flush();
    }

    @Override public void close() {
        closed = true;
        try { listener.close(); } catch (IOException ignored) { }
        for (Socket socket : sockets) try { socket.close(); } catch (IOException ignored) { }
        sockets.clear(); workers.shutdownNow();
    }
}
