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
    private static final int MAX_REGISTRATION = 256 * 1024 * 1024;
    private final InputStream input;
    private final OutputStream output;
    private final SecureRandom random = new SecureRandom();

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
        if (!path.matches("/devtools/(page/[0-9]+|browser(?:/[A-Za-z0-9-]+)?)")) {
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
        if ("Page.addScriptToEvaluateOnNewDocument".equals(method) && params != null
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
            if (length > MAX_MESSAGE || !control && message != null && length > MAX_MESSAGE - message.size()
                    || control && (!fin || length > 125)) throw new IOException("CDP 调试消息过大或分片无效");
            if (control) {
                byte[] payload = read((int) length);
                if (opcode == 8) throw new IOException("Chrome 本地调试连接已关闭");
                if (opcode == 9) frame(10, payload);
                else if (opcode != 10) throw new IOException("CDP 调试控制帧无效");
                continue;
            }
            if (message == null) {
                if (opcode != 1) throw new IOException("CDP 调试消息类型无效");
                if (fin) return utf8(read((int) length));
                message = new ByteArrayOutputStream((int) length);
            } else if (opcode != 0) throw new IOException("CDP 调试消息类型无效");
            message.write(read((int) length));
            if (fin) return utf8(message.toByteArray());
        }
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
