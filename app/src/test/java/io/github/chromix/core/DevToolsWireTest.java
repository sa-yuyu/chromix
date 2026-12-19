package io.github.chromix.core;

import org.junit.Test;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import static org.junit.Assert.*;

public class DevToolsWireTest {
    private static byte[] frame(int opcode, boolean fin, byte[] bytes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write((fin ? 128 : 0) | opcode);
        if (bytes.length < 126) out.write(bytes.length);
        else if (bytes.length <= 65535) {
            out.write(126); out.write(bytes.length >>> 8); out.write(bytes.length);
        } else {
            out.write(127);
            for (int shift = 56; shift >= 0; shift -= 8) out.write((int) ((long) bytes.length >>> shift) & 255);
        }
        out.write(bytes); return out.toByteArray();
    }
    private static byte[] joined(byte[]... parts) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.write(part);
        return out.toByteArray();
    }
    private static DevToolsWire wire(byte[] bytes) {
        return new DevToolsWire(new ByteArrayInputStream(bytes), new ByteArrayOutputStream());
    }
    @Test public void largeTextRepliesStillRequireValidUtf8() throws Exception {
        String prefix = "x".repeat(512 * 1024);
        String mixed = prefix + "下载😀";
        byte[] invalid = joined(prefix.getBytes(StandardCharsets.US_ASCII), new byte[]{(byte) 0xc3});
        DevToolsWire input = wire(joined(frame(1, true, prefix.getBytes(StandardCharsets.US_ASCII)),
                frame(1, true, mixed.getBytes(StandardCharsets.UTF_8)), frame(1, true, invalid)));
        assertEquals(prefix, input.receive());
        assertEquals(mixed, input.receive());
        assertThrows(IOException.class, input::receive);
    }

    @Test public void fragmentedUnicodeWithInterleavedPing() throws Exception {
        byte[] text = "中文 Cookie".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        DevToolsWire wire = new DevToolsWire(new ByteArrayInputStream(joined(
                frame(1, false, Arrays.copyOfRange(text, 0, 2)),
                frame(9, true, new byte[]{42}),
                frame(0, true, Arrays.copyOfRange(text, 2, text.length)))), output);
        assertEquals("中文 Cookie", wire.receive());
        byte[] pong = output.toByteArray();
        assertEquals(138, pong[0] & 255); assertEquals(129, pong[1] & 255);
        assertEquals(42, (pong[6] ^ pong[2]) & 255);
    }
    @Test public void longMessagesAndConsecutiveResponses() throws Exception {
        for (int length : new int[]{0, 125, 126, 65535, 65536}) {
            String value = "x".repeat(length);
            DevToolsWire wire = wire(joined(frame(1, true, value.getBytes(StandardCharsets.UTF_8)),
                    frame(1, true, new byte[]{'y'})));
            assertEquals(value, wire.receive()); assertEquals("y", wire.receive());
        }
    }
    @Test public void outgoingFramesAreMaskedWithoutChangingPayload() throws Exception {
        for (int length : new int[]{3, 126, 65536}) {
            String value = "z".repeat(length);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            new DevToolsWire(new ByteArrayInputStream(new byte[0]), out).send(value);
            byte[] bytes = out.toByteArray();
            assertEquals(129, bytes[0] & 255); assertTrue((bytes[1] & 128) != 0);
            int offset = length < 126 ? 2 : length <= 65535 ? 4 : 10;
            byte[] decoded = new byte[length];
            for (int i = 0; i < length; i++) decoded[i] = (byte) (bytes[offset + 4 + i] ^ bytes[offset + i % 4]);
            assertEquals(value, new String(decoded, StandardCharsets.UTF_8));
        }
    }
    @Test public void largeRegistrationRoundTripsSourceAndSessionOptions() throws Exception {
        String method = "Page.addScriptToEvaluateOnNewDocument";
        for (String tail : new String[]{"", "\"\\\n\t\r/", "中文", "\u0000\b\f"}) {
            String source = "a".repeat(65536) + tail;
            String session = tail.isEmpty() ? "" : "child-\"1";
            JSONObject params = new JSONObject().put("source", source);
            if (!session.isEmpty()) params.put("worldName", "世界\\").put("runImmediately", false)
                    .put("extra", new JSONObject().put("n", 7));
            String original = params.toString();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            new DevToolsWire(new ByteArrayInputStream(new byte[0]), out)
                    .sendLarge(DevToolsWire.encodeCommand(42, method, params, session));
            assertEquals(original, params.toString());
            byte[] frame = out.toByteArray();
            assertEquals(0xff, frame[1] & 255);
            assertEquals(frame.length - 14, java.nio.ByteBuffer.wrap(frame).getLong(2));
            for (int i = 14; i < frame.length; i++) frame[i] ^= frame[10 + (i - 14) % 4];
            JSONObject decoded = new JSONObject(new String(frame, 14, frame.length - 14, StandardCharsets.UTF_8));
            assertEquals(42, decoded.getInt("id"));
            assertEquals(method, decoded.getString("method"));
            assertEquals(!session.isEmpty(), decoded.has("sessionId"));
            assertEquals(session, decoded.optString("sessionId"));
            JSONObject actual = decoded.getJSONObject("params");
            assertEquals(params.length(), actual.length());
            assertEquals(source, actual.getString("source"));
            if (!session.isEmpty()) {
                assertEquals(params.getString("worldName"), actual.getString("worldName"));
                assertFalse(actual.getBoolean("runImmediately"));
                assertEquals(7, actual.getJSONObject("extra").getInt("n"));
            }
        }
    }
    @Test public void rejectsBrokenFramesAndOversizedLengths() throws Exception {
        for (byte[] bad : new byte[][]{
                {(byte) 0x81, (byte) 0x80}, {0, 0}, {(byte) 0x82, 0}, {(byte) 0xc1, 0},
                {9, 0}, {(byte) 0x88, 0}, {(byte) 0x81, 2, 'x'},
                {(byte) 0x81, 1, (byte) 0xff},
                {(byte) 0x81, 127, (byte) 0x80, 0, 0, 0, 0, 0, 0, 0},
                {(byte) 0x81, 127, 0, 0, 0, 0, 1, 0, 0, 0},
                {(byte) 0x89, 126, 0, 126}
        }) {
            assertThrows(IOException.class, () -> wire(bad).receive());
        }
    }
    private void handshake(boolean valid) throws Exception {
        ByteArrayOutputStream request = new ByteArrayOutputStream();
        InputStream response = new InputStream() {
            InputStream body;
            public int read() throws IOException {
                if (body == null) {
                    try {
                        String key = Arrays.stream(request.toString(StandardCharsets.US_ASCII.name()).split("\r\n"))
                                .filter(line -> line.startsWith("Sec-WebSocket-Key: ")).findFirst().orElseThrow()
                                .substring("Sec-WebSocket-Key: ".length());
                        String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
                        body = new ByteArrayInputStream(("HTTP/1.1 101 Switching Protocols\r\n"
                                + "Upgrade: websocket\r\nConnection: keep-alive, Upgrade\r\nSec-WebSocket-Accept: "
                                + (valid ? accept : "wrong") + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    } catch (Exception failure) { throw new IOException(failure); }
                }
                return body.read();
            }
        };
        new DevToolsWire(response, request).upgrade("/devtools/page/123");
    }
    @Test public void verifiesHandshakeAndRejectsInjectedPath() throws Exception {
        handshake(true); assertThrows(IOException.class, () -> handshake(false));
        assertThrows(IOException.class, () -> wire(new byte[0]).upgrade("/devtools/page/1\r\nHost: evil"));
    }
    @Test public void httpDiscoveryRequiresBoundedCompleteResponse() throws Exception {
        assertEquals("{}", wire("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}".getBytes()).version());
        for (String response : new String[]{"HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\n{}",
                "HTTP/1.1 200 OK\r\nContent-Length: 999999\r\n\r\n",
                "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nContent-Length: 0\r\n\r\n",
                "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n"}) {
            assertThrows(IOException.class, () -> wire(response.getBytes()).version());
        }
    }
}
