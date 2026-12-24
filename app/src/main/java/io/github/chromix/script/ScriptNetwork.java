package io.github.chromix.script;

import io.github.chromix.core.RemoteUrls;


import io.github.chromix.BuildConfig;
import io.github.chromix.core.SafeNetworkDns;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.InterruptedIOException;
import okhttp3.Call;
import okhttp3.Challenge;
import okhttp3.Connection;
import okhttp3.ConnectionPool;
import okhttp3.Credentials;
import okhttp3.EventListener;
import okhttp3.Protocol;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okio.BufferedSink;
import java.net.URI;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** Java HTTP transport. Browser cookies are supplied only by an authorized request-local adapter. */
public final class ScriptNetwork {
    static final class HttpStatusException extends IOException implements io.github.chromix.core.HttpStatusCarrier {
        final int status;
        HttpStatusException(int status) { super("HTTP " + status); this.status = status; }
        @Override public int httpStatus() { return status; }
    }
    static final int MAX_BYTES = 512 * 1024;
    private enum TransferKind { STANDARD, XHR }
    // No shared cookie jar, global Authenticator, or automatic redirect/retry.
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .dns(SafeNetworkDns.NO_DNS_REBINDING)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build();
    private static final OkHttpClient HTTP_PUBLIC = HTTP.newBuilder()
            .dns(SafeNetworkDns.PUBLIC_ONLY).build();

    static final class Authentication {
        final String user, password;
        Authentication(String user, String password) {
            this.user = user == null ? "" : user;
            this.password = password == null ? "" : password;
            if (this.user.contains(":") || this.user.indexOf('\0') >= 0 || this.password.indexOf('\0') >= 0
                    || (this.user + this.password).getBytes(StandardCharsets.UTF_8).length > 4096)
                throw new IllegalArgumentException("无效的 HTTP 认证参数或超过 4 KiB");
        }
    }
    static final class Cancellation {
        Timing timing;
        volatile boolean cancelled;
        ScriptPortTransfer binary;
        long deadline = Long.MAX_VALUE;
        volatile Runnable dequeue;
        volatile Call connection;
        private volatile Runnable abortHook;
        void onAbort(Runnable hook) {
            abortHook = hook;
            if (cancelled && hook != null) hook.run();
        }
        void abort() {
            cancelled = true;
            Runnable queued = dequeue; if (queued != null) queued.run();
            Call active = connection; if (active != null) active.cancel();
            Runnable hook = abortHook; if (hook != null) hook.run();
        }
        void check() throws IOException { if (cancelled || Thread.currentThread().isInterrupted()) throw new IOException("请求已取消"); }
    }
    static final class Response {
        int status;
        long loaded, total = -1;
        String statusText, url, headers, mime;
        byte[] bytes;
        String text() { return text(null, true); }
        String text(String overrideMime, boolean complete) {
            Charset charset = StandardCharsets.UTF_8;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("charset\\s*=\\s*[\"']?([^;\"'\\s]+)",
                    java.util.regex.Pattern.CASE_INSENSITIVE).matcher(overrideMime == null || overrideMime.isEmpty() ? mime : overrideMime);
            if (m.find()) try { charset = Charset.forName(m.group(1)); } catch (Exception ignored) { }
            if (bytes == null) return "";
            if (complete) return new String(bytes, charset);
            // A progress snapshot may end halfway through a multibyte character.
            CharBuffer output = CharBuffer.allocate(bytes.length);
            charset.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
                    .decode(ByteBuffer.wrap(bytes), output, false);
            output.flip(); return output.toString();
        }
    }

    static boolean allowed(UserScript script, String page, String address) {
        URI target = RemoteUrls.webUri(address), origin = RemoteUrls.webUri(page);
        if (target == null || origin == null) return false;
        String host = target.getHost().toLowerCase(Locale.ROOT);
        boolean privateOrLoopback = SafeNetworkDns.isPrivateOrLoopbackHost(host);
        if (host.equalsIgnoreCase(origin.getHost())) {
            return !privateOrLoopback || effectivePort(target) == effectivePort(origin);
        }
        for (String declaration : script.values("connect")) {
            String rule = declaration.toLowerCase(Locale.ROOT);
            if (rule.equals("*")) {
                if (!privateOrLoopback) return true;
                continue;
            }
            if (rule.equals("self")) {
                rule = origin.getHost().toLowerCase(Locale.ROOT);
                if (privateOrLoopback && rule.equals(host) && effectivePort(target) != effectivePort(origin)) continue;
            }
            if (rule.startsWith("*.")) rule = rule.substring(2);
            if (host.equals(rule) || (!rule.isEmpty() && host.endsWith("." + rule))) return true;
        }
        return false;
    }

    private static int effectivePort(URI uri) {
        int port = uri.getPort();
        if (port != -1) return port;
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    static Response fetch(String address, String method, Map<String, String> headers, byte[] body,
            int timeout, Predicate<String> allowed, Cancellation cancel) throws IOException {
        return fetch(address, method, headers, body, timeout, allowed, cancel, MAX_BYTES);
    }

    static Response fetch(String address, String method, Map<String, String> headers, byte[] body,
            int timeout, Predicate<String> allowed, Cancellation cancel, int maxBytes) throws IOException {
        return fetch(address, method, headers, body, timeout, allowed, cancel, maxBytes, null);
    }

    interface Observer {
        default void headers(Response response) { }
        default void progress(Response response, long loaded, long total) { }
        default void upload(long loaded, long total) { }
    }

    static Response fetch(String address, String method, Map<String, String> headers, byte[] body,
            int timeout, Predicate<String> allowed, Cancellation cancel, int maxBytes, Observer observer) throws IOException {
        return fetch(address, method, headers, body, timeout, allowed, cancel, maxBytes, observer, null);
    }

    static Response fetch(String address, String method, Map<String, String> headers, byte[] body,
            int timeout, Predicate<String> allowed, Cancellation cancel, int maxBytes, Observer observer,
            Authentication authentication) throws IOException {
        return fetch(address, method, headers, body, timeout, allowed, cancel, maxBytes, observer, authentication, null);
    }

    static Response fetch(String address, String method, Map<String, String> headers, byte[] body,
            int timeout, Predicate<String> allowed, Cancellation cancel, int maxBytes, Observer observer,
            Authentication authentication, CookieAccess cookies) throws IOException {
        return fetchWithClient(HTTP, address, method, headers, body, timeout, allowed, cancel, maxBytes, observer, authentication, cookies);
    }

    static Response fetchPublic(String address, String method, Map<String, String> headers, byte[] body,
            int timeout, Predicate<String> allowed, Cancellation cancel, int maxBytes) throws IOException {
        OkHttpClient client = HTTP_PUBLIC;
        return fetchWithClient(client, address, method, headers, body, timeout, allowed, cancel, maxBytes, null, null, null);
    }

    private static Response fetchWithClient(OkHttpClient client, String address, String method, Map<String, String> headers, byte[] body,
            int timeout, Predicate<String> allowed, Cancellation cancel, int maxBytes, Observer observer,
            Authentication authentication, CookieAccess cookies) throws IOException {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Observer snapshot = observer == null ? null : new Observer() {
                @Override public void headers(Response response) { observer.headers(response); }
                @Override public void upload(long loaded, long total) { observer.upload(loaded, total); }
                @Override public void progress(Response response, long loaded, long total) {
                    response.bytes = output.toByteArray(); observer.progress(response, loaded, total);
                }
            };
            Response result = transferWithClient(client, address, method, headers, ScriptUpload.of(body), timeout, allowed, cancel,
                    output, maxBytes, null, snapshot, authentication, cookies, TransferKind.STANDARD);
            result.bytes = output.toByteArray(); return result;
        }
    }

    interface Progress { void update(long loaded, long total); }
    interface CookieAccess {
        String load(String address, long deadline) throws IOException;
        void save(String address, List<String> headers, long deadline) throws IOException;
    }

    static Response transfer(String address, String method, Map<String, String> headers, byte[] body,
            int timeout, Predicate<String> allowed, Cancellation cancel, OutputStream output,
            long maxBytes, Progress progress) throws IOException {
        return transfer(address, method, headers, body, timeout, allowed, cancel, output, maxBytes, progress, null, null, null);
    }

    static Response transfer(String address, String method, Map<String, String> headers, byte[] body,
            int timeout, Predicate<String> allowed, Cancellation cancel, OutputStream output,
            long maxBytes, Progress progress, Observer observer, Authentication authentication, CookieAccess cookies) throws IOException {
        return download(address, method, headers, ScriptUpload.of(body), timeout, allowed, cancel,
                output, maxBytes, progress, observer, authentication, cookies);
    }

    static Response download(String address, String method, Map<String, String> headers, ScriptUpload body,
            int timeout, Predicate<String> allowed, Cancellation cancel, OutputStream output,
            long maxBytes, Progress progress, Observer observer, Authentication authentication, CookieAccess cookies) throws IOException {
        return transferWithClient(HTTP, address, method, headers, body, timeout, allowed, cancel, output,
                maxBytes, progress, observer, authentication, cookies, TransferKind.STANDARD);
    }

    static Response xhr(String address, String method, Map<String, String> headers, ScriptUpload body,
            int timeout, Predicate<String> allowed, Cancellation cancel, OutputStream output,
            long maxBytes, Observer observer, Authentication authentication, CookieAccess cookies) throws IOException {
        if (ScriptDataUrl.isData(address)) {
            // Local XHR uses the same bounded stream without a connection or a cookie provider.
            remaining(cancel.deadline);
            ScriptDataUrl data = ScriptDataUrl.decode(address, (int) Math.min(maxBytes, ScriptBridgeWire.MAX_BODY_BYTES), cancel);
            remaining(cancel.deadline);
            Response response = new Response();
            response.status = 200;
            response.statusText = "OK";
            response.mime = data.mime;
            response.total = data.bytes.length;
            response.headers = "content-type: " + response.mime + "\r\n";
            // The renderer has the original URL. Do not echo a potentially large payload in every event.
            if (observer != null) observer.headers(response);
            cancel.check();
            output.write(data.bytes);
            response.loaded = response.total;
            return response;
        }
        return transferWithClient(HTTP, address, method, headers, body, timeout, allowed, cancel, output,
                maxBytes, null, observer, authentication, cookies, TransferKind.XHR);
    }

    /** Durations across calls, including redirects. Never retain a Call or its parameters. */
    static final class Timing {
        enum Phase { acquire, dns, tcp, tls, send, waitHeaders, body, done }
        private final long[] nanos = new long[Phase.values().length];
        private Phase current;
        private long since;
        private int calls, connects;
        private Boolean reused;

        synchronized void enter(Phase next) {
            long now = System.nanoTime();
            if (since != 0) nanos[current.ordinal()] += now - since;
            if (next == Phase.acquire) {
                calls++;
                reused = null;
            }
            if (next == Phase.tcp) connects++;
            current = next;
            since = now;
        }

        synchronized void acquired(boolean pooled) {
            reused = pooled;
            enter(Phase.send);
        }

        synchronized void stop() {
            if (since != 0) nanos[current.ordinal()] += System.nanoTime() - since;
            since = 0;
        }

        synchronized String fields() {
            if (current == null) return "";
            StringBuilder out = new StringBuilder(" phase=").append(current)
                    .append(" calls=").append(calls).append(" connects=").append(connects);
            if (reused != null) out.append(" reused=").append(reused);
            for (Phase phase : Phase.values()) {
                if (phase == Phase.done) continue;
                long duration = nanos[phase.ordinal()];
                if (current == phase && since != 0) duration += System.nanoTime() - since;
                if (duration > 0 || current == phase)
                    out.append(' ').append(phase).append("Ms=").append(duration / 1_000_000);
            }
            return out.toString();
        }
    }

    private static final class ConnectionAttempt extends EventListener {
        private final Timing timing;
        ConnectionAttempt(Timing timing) { this.timing = timing; }
        private boolean connecting, pooledHttp1, headersReceived;
        private Connection connection;
        private boolean closeAfterBody;

        @Override public void callStart(Call call) {
            if (timing != null) timing.enter(Timing.Phase.acquire);
        }
        @Override public void dnsStart(Call call, String domain) {
            if (timing != null) timing.enter(Timing.Phase.dns);
        }
        @Override public void connectStart(Call call, InetSocketAddress address, Proxy proxy) {
            connecting = true;
            if (timing != null) timing.enter(Timing.Phase.tcp);
        }
        @Override public void secureConnectStart(Call call) {
            if (timing != null) timing.enter(Timing.Phase.tls);
        }
        @Override public void connectionAcquired(Call call, Connection connection) {
            if (timing != null) timing.acquired(!connecting);
            this.connection = connection;
            pooledHttp1 = !connecting && connection.protocol() == Protocol.HTTP_1_1;
        }
        @Override public void requestHeadersEnd(Call call, Request request) {
            if (timing != null && request.body() == null) timing.enter(Timing.Phase.waitHeaders);
        }
        @Override public void requestBodyEnd(Call call, long byteCount) {
            if (timing != null) timing.enter(Timing.Phase.waitHeaders);
        }
        @Override public void responseHeadersEnd(Call call, okhttp3.Response response) {
            if (timing != null) timing.enter(Timing.Phase.body);
            headersReceived = true;
            // OkHttp 4.12 handles explicit Connection: close but pools length-delimited
            // HTTP/1.0 responses even when the peer never opted into keep-alive.
            closeAfterBody = response.protocol() == Protocol.HTTP_1_0
                    && !"keep-alive".equalsIgnoreCase(response.header("Connection"));
        }
        @Override public void responseBodyEnd(Call call, long byteCount) {
            // This runs before OkHttp releases the connection, including for empty bodies.
            if (closeAfterBody && connection != null && connection.protocol() == Protocol.HTTP_1_1) {
                try { connection.socket().close(); } catch (IOException ignored) { }
            }
        }

        boolean stale(IOException failure) {
            return pooledHttp1 && !headersReceived && !(failure instanceof InterruptedIOException)
                    && (failure instanceof SocketException || failure instanceof EOFException
                        || failure.getCause() instanceof EOFException);
        }
    }

    private static Response transferWithClient(OkHttpClient client, String address, String method, Map<String, String> headers, ScriptUpload body,
            int timeout, Predicate<String> allowed, Cancellation cancel, OutputStream output,
            long maxBytes, Progress progress, Observer observer, Authentication authentication, CookieAccess cookies,
            TransferKind kind) throws IOException {
        String target = RemoteUrls.httpRequestUrl(address);
        String upperMethod = method.toUpperCase(Locale.ROOT);
        if (!method.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+") || List.of("CONNECT", "TRACE", "TRACK").contains(upperMethod))
            throw new IllegalArgumentException("不支持的请求方法：" + method);
        if (List.of("DELETE", "GET", "HEAD", "OPTIONS", "POST", "PUT").contains(upperMethod)) method = upperMethod;
        int duration = timeout == 0 ? 30000 : timeout;
        long deadline = Math.min(cancel.deadline, timeout < 0 ? Long.MAX_VALUE : System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(duration));
        remaining(deadline);
        Map<String, String> requestHeaders = new LinkedHashMap<>(headers);
        for (Map.Entry<String, String> header : requestHeaders.entrySet()) {
            if (!header.getKey().matches("[!#$%&'*+.^_|~0-9A-Za-z-]+")
                    || header.getValue().contains("\r") || header.getValue().contains("\n")
                    || List.of("host", "content-length", "connection", "transfer-encoding")
                            .contains(header.getKey().toLowerCase(Locale.ROOT)))
                throw new IllegalArgumentException("无效或受限制的请求头");
        }
        int maxRedirects = kind == TransferKind.XHR ? 20 : 5;
        boolean retryStale = kind == TransferKind.XHR && (method.equals("GET") || method.equals("HEAD"));
        boolean freshConnection = false;
        int redirects = 0, attempts = 0;
        boolean authenticated = false;
        while (true) {
            cancel.check();
            if (!allowed.test(target)) throw new IOException("@connect 未允许目标主机");
            String browserCookies = cookies == null ? null : cookies.load(target, deadline);
            cancel.check();
            long remaining = remaining(deadline);
            Request.Builder request = new Request.Builder().url(target)
                    .header("User-Agent", "Chrome-Userscripts/" + BuildConfig.VERSION_NAME);
            if (browserCookies != null && !browserCookies.isEmpty()) request.header("Cookie", browserCookies);
            requestHeaders.forEach(request::header);
            RequestBody payload = null;
            if (!method.equals("GET") && !method.equals("HEAD")) {
                boolean required = List.of("POST", "PUT", "PATCH", "PROPPATCH", "REPORT").contains(method);
                if (body != null || required) {
                    ScriptUpload source = body == null ? ScriptUpload.EMPTY : body;
                    Observer progressObserver = attempts == 0 && body != null ? observer : null;
                    payload = new RequestBody() {
                        @Override public MediaType contentType() { return null; }
                        @Override public long contentLength() { return source.length(); }
                        @Override public void writeTo(BufferedSink sink) throws IOException {
                            source.writeTo(sink, cancel, deadline, progressObserver);
                        }
                    };
                }
            }
            OkHttpClient.Builder builder = client.newBuilder().callTimeout(remaining, TimeUnit.MILLISECONDS)
                    .connectTimeout(remaining, TimeUnit.MILLISECONDS).readTimeout(remaining, TimeUnit.MILLISECONDS)
                    .writeTimeout(remaining, TimeUnit.MILLISECONDS);
            ConnectionAttempt attempt = new ConnectionAttempt(cancel.timing);
            builder.eventListener(attempt);
            if (freshConnection) {
                // Bypass only this request's pool; other tabs may have healthy connections.
                builder.connectionPool(new ConnectionPool(0, 1, TimeUnit.SECONDS));
                freshConnection = false;
            }
            Call call = builder.build().newCall(request.method(method, payload).build());
            cancel.connection = call; attempts++;
            try {
                cancel.check();
                okhttp3.Response received;
                try {
                    received = call.execute();
                } catch (IOException failure) {
                    if (!retryStale || !attempt.stale(failure) || call.isCanceled()) throw failure;
                    cancel.check();
                    remaining(deadline);
                    retryStale = false;
                    freshConnection = true;
                    continue;
                }
                try (okhttp3.Response response = received) {
                    int status = response.code();
                    if (cookies != null) cookies.save(target, response.headers("Set-Cookie"), deadline);
                    cancel.check(); remaining(deadline);
                    // Match XHR's challenge flow for Basic only. Never cache supplied credentials.
                    if (status == 401 && authentication != null && !authenticated
                            && requestHeaders.keySet().stream().noneMatch(key -> key.equalsIgnoreCase("Authorization"))) {
                        Challenge basic = response.challenges().stream()
                                .filter(challenge -> challenge.scheme().equalsIgnoreCase("Basic")).findFirst().orElse(null);
                        if (basic != null) {
                            requestHeaders.put("Authorization", Credentials.basic(authentication.user, authentication.password, basic.charset()));
                            authenticated = true; continue;
                        }
                    }
                    if (List.of(301, 302, 303, 307, 308).contains(status)) {
                        if (redirects++ >= maxRedirects) throw new IOException("重定向次数过多");
                        String location = response.header("Location");
                        if (location == null) throw new IOException("重定向缺少地址");
                        String next = RemoteUrls.httpRequestUrl(URI.create(target).resolve(location).toString());
                        if (URI.create(target).getScheme().equalsIgnoreCase("https")
                                && !URI.create(next).getScheme().equalsIgnoreCase("https")) throw new IOException("拒绝 HTTPS 降级");
                        if (!RemoteUrls.sameOrigin(target, next)) {
                            requestHeaders.keySet().removeIf(key -> key.equalsIgnoreCase("Authorization")
                                    || key.equalsIgnoreCase("Proxy-Authorization")
                                    || key.equalsIgnoreCase("Cookie") || key.equalsIgnoreCase("Cookie2"));
                            authentication = null; // Cannot reintroduce credentials on a later challenge, even after a round trip.
                        }
                        if (status == 303 || ((status == 301 || status == 302) && method.equals("POST"))) {
                            if (!method.equals("HEAD")) method = "GET";
                            body = null;
                            requestHeaders.keySet().removeIf(key -> key.equalsIgnoreCase("Content-Type")
                                    || key.equalsIgnoreCase("Content-Encoding"));
                        }
                        target = next; continue;
                    }
                    // A 304 can describe the cached representation's length without sending any bytes.
                    boolean hasBody = !method.equals("HEAD") && status != 304 && status != 204 && status != 205;
                    long total = 0;
                    if (hasBody) total = response.body() == null ? -1 : response.body().contentLength();
                    if (method.equals("HEAD")) {
                        total = -1;
                        try { total = Long.parseLong(response.header("Content-Length", "-1")); }
                        catch (NumberFormatException ignored) { }
                    }
                    if (hasBody && total > maxBytes) throw new IOException("响应超过大小上限：" + maxBytes + " bytes");
                    Response result = new Response(); result.total = total;
                    result.status = status; result.statusText = response.message(); result.url = target;
                    result.mime = response.header("Content-Type", "application/octet-stream");
                    StringBuilder responseHeaders = new StringBuilder();
                    for (int i = 0; i < response.headers().size(); i++) {
                        String header = response.headers().name(i);
                        // XHR never exposes cookie-setting response headers, including HttpOnly values.
                        if (header.equalsIgnoreCase("Set-Cookie") || header.equalsIgnoreCase("Set-Cookie2")) continue;
                        responseHeaders.append(response.headers().name(i)).append(": ").append(response.headers().value(i)).append("\r\n");
                        if (responseHeaders.length() > 32 * 1024) throw new IOException("响应头过大");
                    }
                    result.headers = responseHeaders.toString();
                    if (observer != null) observer.headers(result);
                    if (!hasBody) {
                        if (cancel.timing != null) cancel.timing.enter(Timing.Phase.done);
                        return result;
                    }
                    InputStream stream = response.body() == null ? null : response.body().byteStream();
                    byte[] buffer = new byte[8192];
                    long loaded = 0, lastProgress = 0;
                    while (stream != null) {
                        cancel.check(); remaining(deadline);
                        int size = stream.read(buffer); if (size == -1) break;
                        if (loaded > maxBytes - size) throw new IOException("响应超过大小上限：" + maxBytes + " bytes");
                        output.write(buffer, 0, size); loaded += size; result.loaded = loaded;
                        long now = System.nanoTime();
                        if (now - lastProgress >= TimeUnit.MILLISECONDS.toNanos(250)) {
                            if (progress != null) progress.update(loaded, total);
                            if (observer != null) observer.progress(result, loaded, total);
                            lastProgress = now;
                        }
                    }
                    if (total >= 0 && loaded != total) throw new IOException("响应传输不完整");
                    cancel.check();
                    if (progress != null) progress.update(loaded, total);
                    if (observer != null && loaded > 0) observer.progress(result, loaded, total);
                    if (cancel.timing != null) cancel.timing.enter(Timing.Phase.done);
                    return result;
                }
            } catch (InterruptedIOException failure) {
                if (!cancel.cancelled && !(failure instanceof SocketTimeoutException)) {
                    SocketTimeoutException timedOut = new SocketTimeoutException("请求超时"); timedOut.initCause(failure); throw timedOut;
                }
                throw failure;
            } finally {
                if (cancel.timing != null) cancel.timing.stop();
                call.cancel();
                cancel.connection = null;
            }
        }
    }

    static long remaining(long deadline) throws SocketTimeoutException {
        if (deadline == Long.MAX_VALUE) return 0; // OkHttp: no timeout; GM timeout omitted/0.
        long millis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (millis <= 0) throw new SocketTimeoutException("请求超时");
        return millis;
    }
}
