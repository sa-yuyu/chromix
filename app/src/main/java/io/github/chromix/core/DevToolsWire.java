package io.github.chromix.core;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** RFC 6455 client for Chrome's authenticated local socket. No TCP listener. */
public final class DevToolsWire {
    public static final int MAX_MESSAGE = 8 * 1024 * 1024;
    public static final int MAX_DISCARD_MESSAGE = 256 * 1024 * 1024;
    private static final int DISCARD_HEAD_BYTES = 512;
    private static final int DISCARD_BUFFER_BYTES = 16 * 1024;
    private static final int MAX_REGISTRATION = 256 * 1024 * 1024;
    private final InputStream input;
    private final OutputStream output;
    private final SecureRandom random = new SecureRandom();
    private volatile long skippedOversizedCount;

    long skippedOversizedCount() { return skippedOversizedCount; }

    public DevToolsWire(InputStream input, OutputStream output) {
        this.input = input; this.output = output;
    }

    private Map<String, String> headers(String request, int status) throws IOException {
        output.write(request.getBytes(StandardCharsets.US_ASCII)); output.flush();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int end = 0;
        while (end != 0x0d0a0d0a) {
            if (bytes.size() >= 16 * 1024) throw new IOException("CDP 调试响应头过大");
            int b = readByte(); bytes.write(b); end = (end << 8) | b;
        }
        String[] lines = bytes.toString(StandardCharsets.US_ASCII.name()).split("\r\n");
        if (!lines[0].matches("HTTP/1\\.[01] " + status + "( .*)?")) {
            String[] statusLine = lines[0].split(" ", 3);
            String code = statusLine.length > 1 && statusLine[1].matches("[0-9]{3}") ? statusLine[1] : "未知";
            throw new IOException("Chrome 本地调试入口不可用（HTTP " + code + "）");
        }
        Map<String, String> result = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) throw new IOException("CDP 调试响应头无效");
            String key = lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT);
            if (result.put(key, lines[i].substring(colon + 1).trim()) != null) {
                throw new IOException("CDP 调试响应头重复");
            }
        }
        return result;
    }

    public String version() throws IOException { return discover("/json/version", 64 * 1024); }
    public String targets() throws IOException { return discover("/json/list", 2 * 1024 * 1024); }

    private String discover(String path, int limit) throws IOException {
        Map<String, String> headers = headers("GET " + path + " HTTP/1.1\r\nHost: localhost\r\n"
                + "Connection: close\r\n\r\n", 200);
        int length;
        try { length = Integer.parseInt(headers.getOrDefault("content-length", "")); }
        catch (NumberFormatException failure) { throw new IOException("CDP 调试响应长度无效"); }
        if (length < 0 || length > limit || headers.containsKey("transfer-encoding")) {
            throw new IOException("CDP 调试响应长度无效");
        }
        return utf8(read(length));
    }

    public void upgrade(String path) throws IOException {
        if (!path.matches("/devtools/(page/(?:[0-9]+|[A-Fa-f0-9]{32})|browser(?:/[A-Za-z0-9-]+)?)")) {
            throw new IOException("CDP 调试目标无效");
        }
        byte[] nonce = new byte[16]; random.nextBytes(nonce);
        String key = Base64.getEncoder().encodeToString(nonce);
        Map<String, String> headers = headers("GET " + path + " HTTP/1.1\r\nHost: localhost\r\n"
                + "Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n\r\n", 101);
        String expected;
        try {
            expected = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IOException(impossible); }
        boolean connection = java.util.Arrays.stream(headers.getOrDefault("connection", "").split(","))
                .anyMatch(value -> value.trim().equalsIgnoreCase("upgrade"));
        if (!"websocket".equalsIgnoreCase(headers.get("upgrade")) || !connection
                || !expected.equals(headers.get("sec-websocket-accept"))
                || headers.containsKey("sec-websocket-extensions")
                || headers.containsKey("sec-websocket-protocol")) {
            throw new IOException("CDP 调试连接握手失败");
        }
    }

    public void send(String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_MESSAGE) throw new IOException("调试消息过大");
        frame(1, bytes);
    }

    static byte[] encodeCommand(int id, String method, JSONObject params, String sessionId)
            throws JSONException, IOException {
        JSONObject message = new JSONObject().put("id", id).put("method", method);
        if (!sessionId.isEmpty()) message.put("sessionId", sessionId);
        if (CdpScriptRegistry.ADD.equals(method) && params != null
                && params.opt("source") instanceof String source && source.length() >= 64 * 1024) {
            byte[] encoded = registration(message, params, source);
            if (encoded != null) return encoded;
        }
        return message.put("params", params).toString().getBytes(StandardCharsets.UTF_8);
    }

    // Only inline the large ASCII source. Keep JSON handling for arbitrary options and session IDs.
    private static byte[] registration(JSONObject message, JSONObject params, String source)
            throws JSONException, IOException {
        if (source.length() > MAX_REGISTRATION) throw new IOException("脚本预注册消息超过传输上限");
        int escaped = 0;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '"' || c == '\\' || c == '\n' || c == '\r' || c == '\t') escaped++;
            else if (c < ' ' || c > 127) return null;
        }
        JSONObject options = new JSONObject();
        for (var keys = params.keys(); keys.hasNext();) {
            String key = keys.next();
            if (!key.equals("source")) options.put(key, params.get(key));
        }
        String envelope = message.toString(), fields = options.toString();
        byte[] prefix = (envelope.substring(0, envelope.length() - 1) + ",\"params\":"
                + fields.substring(0, fields.length() - 1) + (options.length() == 0 ? "" : ",")
                + "\"source\":\"").getBytes(StandardCharsets.UTF_8);
        long size = (long) prefix.length + source.length() + escaped + 3;
        if (size > MAX_REGISTRATION) throw new IOException("脚本预注册消息超过传输上限");
        byte[] bytes = java.util.Arrays.copyOf(prefix, (int) size);
        int at = prefix.length;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '"' || c == '\\' || c < ' ') {
                bytes[at++] = '\\';
                if (c == '\n') c = 'n';
                else if (c == '\r') c = 'r';
                else if (c == '\t') c = 't';
            }
            bytes[at++] = (byte) c;
        }
        bytes[at++] = '"'; bytes[at++] = '}'; bytes[at] = '}';
        return bytes;
    }

    void sendLarge(byte[] bytes) throws IOException {
        if (bytes.length > MAX_REGISTRATION) throw new IOException("脚本预注册消息超过传输上限");
        frame(1, bytes);
    }

    private synchronized void frame(int opcode, byte[] payload) throws IOException {
        int length = payload.length;
        int key = length < 126 ? 2 : length <= 65535 ? 4 : 10;
        byte[] header = new byte[key + 4];
        random.nextBytes(header);
        header[0] = (byte) (0x80 | opcode);
        header[1] = (byte) (0x80 | (key == 2 ? length : key == 4 ? 126 : 127));
        for (int i = 2; i < key; i++) header[i] = (byte) ((long) length >>> (8 * (key - i - 1)));
        output.write(header);
        // Each payload belongs to this frame, including received ping bodies used for pong.
        int i = 0;
        for (; i <= length - 4; i += 4) {
            payload[i] ^= header[key]; payload[i + 1] ^= header[key + 1];
            payload[i + 2] ^= header[key + 2]; payload[i + 3] ^= header[key + 3];
        }
        for (; i < length; i++) payload[i] ^= header[key + (i & 3)];
        output.write(payload);
        output.flush();
    }

    public String receive() throws IOException {
        ByteArrayOutputStream message = null;
        boolean discarding = false;
        long discardedBytes = 0;
        ByteArrayOutputStream discardHead = null;
        while (true) {
            int first = readByte(), second = readByte(), opcode = first & 15;
            boolean fin = (first & 128) != 0, control = (opcode & 8) != 0;
            if ((first & 112) != 0 || (second & 128) != 0) throw new IOException("CDP 调试帧无效");
            long length = second & 127;
            if (length == 126) length = ((long) readByte() << 8) | readByte();
            else if (length == 127) {
                length = 0;
                for (int i = 0; i < 8; i++) {
                    int b = readByte();
                    if (i == 0 && b >= 128) throw new IOException("CDP 调试帧长度无效");
                    length = (length << 8) | b;
                }
            }
            if (control) {
                if (!fin || length > 125) throw new IOException("CDP 调试控制帧无效");
                byte[] payload = read((int) length);
                if (opcode == 8) throw new IOException("Chrome 本地调试连接已关闭");
                if (opcode == 9) frame(10, payload);
                else if (opcode != 10) throw new IOException("CDP 调试控制帧无效");
                continue;
            }
            if (message == null && !discarding) {
                if (opcode != 1) throw new IOException("CDP 调试消息类型无效");
            } else if (opcode != 0) {
                throw new IOException("CDP 调试消息类型无效");
            }
            long buffered = discarding ? discardedBytes : (message == null ? 0L : message.size());
            if (length > MAX_DISCARD_MESSAGE - buffered) throw new IOException("CDP 调试消息超过上限");
            if (!discarding && length <= MAX_MESSAGE - buffered) {
                if (message == null && fin) return utf8(read((int) length));
                if (message == null) message = new ByteArrayOutputStream((int) length);
                message.write(read((int) length));
                if (fin) return utf8(message.toByteArray());
                continue;
            }
            if (!discarding) {
                discarding = true;
                discardHead = new ByteArrayOutputStream(DISCARD_HEAD_BYTES);
                if (message != null) {
                    byte[] prior = message.toByteArray();
                    discardHead.write(prior, 0, Math.min(prior.length, DISCARD_HEAD_BYTES));
                    discardedBytes = prior.length;
                    message = null;
                }
            }
            drain(length, discardHead);
            discardedBytes += length;
            if (!fin) continue;
            byte[] head = discardHead.toByteArray();
            discarding = false;
            discardedBytes = 0;
            discardHead = null;
            String synthetic = oversizedResponse(head);
            if (synthetic != null) return synthetic;
            skippedOversizedCount++;
        }
    }

    private void drain(long length, ByteArrayOutputStream head) throws IOException {
        if (length <= 0) return;
        byte[] buffer = new byte[(int) Math.min(length, DISCARD_BUFFER_BYTES)];
        long remaining = length;
        while (remaining > 0) {
            int want = (int) Math.min(remaining, buffer.length);
            int count = input.read(buffer, 0, want);
            if (count < 0) throw new EOFException("Chrome 本地调试响应不完整");
            if (head != null && head.size() < DISCARD_HEAD_BYTES) {
                head.write(buffer, 0, Math.min(count, DISCARD_HEAD_BYTES - head.size()));
            }
            remaining -= count;
        }
    }

    /** Synthesizes a CDP error response if the discarded message starts like a top-level response. */
    static String oversizedResponse(byte[] head) {
        if (head == null || head.length == 0) return null;
        String text = new String(head, StandardCharsets.UTF_8);
        int[] pos = {0};
        skipWs(text, pos);
        if (pos[0] >= text.length() || text.charAt(pos[0]) != '{') return null;
        pos[0]++;
        Integer id = null;
        String sessionId = "";
        while (true) {
            skipWs(text, pos);
            if (pos[0] >= text.length()) break;
            char ch = text.charAt(pos[0]);
            if (ch == '}') break;
            String key = parseJsonString(text, pos, 64);
            if (key == null) break;
            skipWs(text, pos);
            if (pos[0] >= text.length() || text.charAt(pos[0]) != ':') break;
            pos[0]++;
            skipWs(text, pos);
            if ("method".equals(key)) return null;
            if ("params".equals(key) || "result".equals(key) || "error".equals(key)) break;
            if ("id".equals(key)) {
                Integer parsed = parsePositiveInt(text, pos);
                if (parsed == null) return null;
                id = parsed;
            } else if ("sessionId".equals(key)) {
                String parsed = parseJsonString(text, pos, 128);
                if (parsed == null) return null;
                sessionId = parsed;
            } else {
                break;
            }
            skipWs(text, pos);
            if (pos[0] >= text.length()) break;
            char next = text.charAt(pos[0]);
            if (next == ',') {
                pos[0]++;
                continue;
            }
            break;
        }
        if (id == null) return null;
        try {
            JSONObject reply = new JSONObject()
                    .put("id", id.intValue())
                    .put("error", new JSONObject().put("code", -32000).put("message", "CDP 响应超过大小限制"));
            if (!sessionId.isEmpty()) reply.put("sessionId", sessionId);
            return reply.toString();
        } catch (JSONException impossible) {
            return null;
        }
    }

    private static void skipWs(String s, int[] pos) {
        while (pos[0] < s.length()) {
            char c = s.charAt(pos[0]);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') pos[0]++;
            else break;
        }
    }

    private static Integer parsePositiveInt(String s, int[] pos) {
        int start = pos[0];
        long value = 0;
        while (pos[0] < s.length()) {
            char c = s.charAt(pos[0]);
            if (c < '0' || c > '9') break;
            value = value * 10 + (c - '0');
            if (value > Integer.MAX_VALUE) return null;
            pos[0]++;
        }
        if (pos[0] == start || value <= 0) return null;
        if (pos[0] < s.length()) {
            char after = s.charAt(pos[0]);
            if (after == '.' || after == 'e' || after == 'E') return null;
        }
        return (int) value;
    }

    private static String parseJsonString(String s, int[] pos, int maxLen) {
        if (pos[0] >= s.length() || s.charAt(pos[0]) != '"') return null;
        pos[0]++;
        StringBuilder out = new StringBuilder();
        while (pos[0] < s.length()) {
            char c = s.charAt(pos[0]++);
            if (c == '"') return out.toString();
            if (c < 0x20 || out.length() >= maxLen) return null;
            if (c == '\\') {
                if (pos[0] >= s.length()) return null;
                char esc = s.charAt(pos[0]++);
                switch (esc) {
                    case '"', '\\', '/' -> out.append(esc);
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (pos[0] + 4 > s.length()) return null;
                        try {
                            out.append((char) Integer.parseInt(s.substring(pos[0], pos[0] + 4), 16));
                            pos[0] += 4;
                        } catch (NumberFormatException bad) {
                            return null;
                        }
                    }
                    default -> { return null; }
                }
            } else {
                out.append(c);
            }
        }
        return null;
    }

    private int readByte() throws IOException {
        int b = input.read();
        if (b < 0) throw new EOFException("Chrome 本地调试连接已断开");
        return b;
    }

    private byte[] read(int length) throws IOException {
        byte[] bytes = new byte[length]; int offset = 0;
        while (offset < length) {
            int count = input.read(bytes, offset, length - offset);
            if (count < 0) throw new EOFException("Chrome 本地调试响应不完整");
            offset += count;
        }
        return bytes;
    }

    private static String utf8(byte[] bytes) throws IOException {
        // Large Base64 replies are ASCII. Avoid a full UTF-16 buffer for these frames.
        if (bytes.length >= 8192) {
            int i = 0;
            while (i < bytes.length && bytes[i] >= 0) i++;
            if (i == bytes.length) return new String(bytes, StandardCharsets.US_ASCII);
        }
        try { return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (CharacterCodingException failure) { throw new IOException("CDP 调试响应编码无效"); }
    }
}
