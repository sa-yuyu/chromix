package io.github.chromix.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class CdpClientTest {
    @Test public void failedCssWriteReportsStageAndCauseWithoutPayload() throws Exception {
        var output = new java.io.OutputStream() {
            @Override public void write(int value) throws java.io.IOException {
                throw new java.io.IOException("sensitive target", new java.net.SocketException("private path"));
            }
        };
        try (CdpClient client = new CdpClient(new DevToolsWire(null, output))) {
            var result = client.commandAsync("CSS.setStyleSheetText", new JSONObject(), 5000);
            String reason = result.handle((value, failure) -> failure.getMessage()).get(2, TimeUnit.SECONDS);
            assertTrue(reason, reason.contains("CSS.setStyleSheetText"));
            assertTrue(client.closeFields().contains("cause=write"));
            assertFalse(client.closeFields().contains("private"));
            assertTrue(reason, reason.contains("IOException → SocketException"));
            assertTrue(reason, reason.contains("位置　"));
            assertFalse(reason.contains("sensitive"));
            assertFalse(reason.contains("private"));
        }
    }

    @Test public void readErrorsKeepEvidenceAndDropRawMessages() throws Exception {
        var input = new java.io.InputStream() {
            @Override public int read() throws java.io.IOException {
                throw new java.io.IOException("private address");
            }
        };
        try (CdpClient client = new CdpClient(new DevToolsWire(input, null))) {
            client.read();
            String reason = client.commandAsync("Page.enable", new JSONObject(), 5000)
                    .handle((value, failure) -> failure.getMessage()).get(2, TimeUnit.SECONDS);
            assertTrue(reason, reason.contains("读取调试连接失败"));
            assertTrue(client.closeFields().contains("cause=read"));
            assertFalse(client.closeFields().contains("private"));
            assertTrue(reason, reason.contains("IOException"));
            assertFalse(reason.contains("private"));
        }
    }

    @Test public void onlyRootTargetOrRendererExitRequiresCheckingWebContents() throws Exception {
        Set<String> recheck = Set.of("target_closed", "Render process gone.");
        for (String reason : new String[]{"target_closed", "Render process gone.", "Render process gone",
                "target_closed_other", "replaced_with_devtools", ""}) {
            for (boolean child : new boolean[]{false, true}) {
                JSONObject event = new JSONObject().put("method", "Inspector.detached")
                        .put("params", new JSONObject().put("reason", reason));
                if (child) event.put("sessionId", "child");
                byte[] payload = event.toString().getBytes(StandardCharsets.UTF_8);
                assertTrue(payload.length < 126);
                ByteArrayOutputStream frame = new ByteArrayOutputStream();
                frame.write(0x81);
                frame.write(payload.length);
                frame.write(payload);
                DevToolsWire wire = new DevToolsWire(new ByteArrayInputStream(frame.toByteArray()), null);
                try (CdpClient client = new CdpClient(wire)) {
                    client.read();
                    client.close("target_closed");
                    String expected = child ? "eof" : switch (reason) {
                        case "target_closed" -> "target_closed";
                        case "Render process gone." -> "renderer_gone";
                        case "replaced_with_devtools" -> "replaced";
                        default -> "detached";
                    };
                    assertEquals("cause=" + expected, client.closeFields());
                    assertEquals(reason, !child && recheck.contains(reason), client.needsTargetRecheck());
                }
            }
        }
    }

    @Test public void expiredCommandsNeverReachWireAndNextCommandStillWorks() throws Exception {
        for (String mode : new String[]{"cancel", "detach", "timeout"}) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            CountDownLatch encoding = new CountDownLatch(1), resume = new CountDownLatch(1);
            AtomicInteger written = new AtomicInteger();
            JSONObject params = new JSONObject() {
                @Override public Object opt(String key) {
                    if (key.equals("source")) {
                        encoding.countDown();
                        try { if (!resume.await(5, TimeUnit.SECONDS)) throw new IllegalStateException(); }
                        catch (InterruptedException e) { throw new IllegalStateException(e); }
                    }
                    return super.opt(key);
                }
            };
            try (CdpClient client = new CdpClient(new DevToolsWire(null, output))) {
                CompletableFuture<?> first = client.scripts("child").addAsync(
                        params, mode.equals("timeout") ? 250 : 5000, false, written::incrementAndGet);
                assertTrue(encoding.await(2, TimeUnit.SECONDS));
                if (mode.equals("cancel")) first.cancel(false);
                if (mode.equals("detach")) client.sessionsDetached(Set.of("child"));
                assertTrue(first.handle((v, error) -> error != null).get(2, TimeUnit.SECONDS));
                CountDownLatch next = new CountDownLatch(1);
                client.commandAsync("", "Page.enable", new JSONObject(), 5000, false, next::countDown);
                resume.countDown();
                assertTrue(next.await(2, TimeUnit.SECONDS));
                assertEquals(mode, 0, written.get());
                byte[] bytes = output.toByteArray();
                assertEquals(mode, 6 + (bytes[1] & 127), bytes.length);
            } finally { resume.countDown(); }
        }
    }

    @Test public void malformedResultOnlyFailsItsOwner() throws Exception {
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        for (String message : new String[]{"{\"id\":999}", "{\"id\":1,\"result\":false}", "{\"id\":2,\"result\":{}}"}) {
            frames.write(0x81);
            frames.write(message.length());
            frames.write(message.getBytes(StandardCharsets.UTF_8));
        }
        try (CdpClient client = new CdpClient(new DevToolsWire(
                new ByteArrayInputStream(frames.toByteArray()), new ByteArrayOutputStream()))) {
            var bad = client.commandAsync("", "Page.enable", new JSONObject(), 5000, false, null);
            var good = client.commandAsync("", "Network.enable", new JSONObject(), 5000, false, null);
            client.read();
            assertTrue(bad.isCompletedExceptionally());
            assertEquals(0, good.get().length());
        }
    }

    @Test public void closeCompletesCallbacksOutsideClientLock() throws Exception {
        try (CdpClient client = new CdpClient(new DevToolsWire(null, new ByteArrayOutputStream()))) {
            var locked = client.commandAsync("", "Page.enable", new JSONObject(), 5000, false, null)
                    .handle((value, error) -> Thread.holdsLock(client));
            client.close();
            assertFalse(locked.get(1, TimeUnit.SECONDS));
        }
    }

    @Test public void oversizedEventAndOversizedResponseKeepConnectionAlive() throws Exception {
        String ok = "{\"id\":2,\"result\":{}}";
        byte[] okFrame = DevToolsWireTest.frameHeader(1, true, ok.length());
        ByteArrayOutputStream tail = new ByteArrayOutputStream();
        tail.write(okFrame);
        tail.write(ok.getBytes(StandardCharsets.UTF_8));
        var input = DevToolsWireTest.concat(
                DevToolsWireTest.streamFrame(1, true,
                        "{\"method\":\"Runtime.consoleAPICalled\",\"params\":{\"v\":\"",
                        DevToolsWire.MAX_MESSAGE + 256L, "\"}}"),
                DevToolsWireTest.streamFrame(1, true,
                        "{\"id\":1,\"result\":{\"data\":\"",
                        DevToolsWire.MAX_MESSAGE + 256L, "\"}}"),
                new ByteArrayInputStream(tail.toByteArray()));
        try (CdpClient client = new CdpClient(new DevToolsWire(input, new ByteArrayOutputStream()))) {
            var oversizedCmd = client.commandAsync("", "Runtime.evaluate", new JSONObject(), 5000, false, null);
            var validCmd = client.commandAsync("", "Page.enable", new JSONObject(), 5000, false, null);
            client.read();
            Throwable failure = oversizedCmd.handle((v, e) -> e).get(2, TimeUnit.SECONDS);
            assertTrue("Expected ProtocolException, got " + failure, failure instanceof CdpErrors.ProtocolException);
            assertEquals(-32000, ((CdpErrors.ProtocolException) failure).code);
            assertEquals(0, validCmd.get(2, TimeUnit.SECONDS).length());
            assertEquals("cause=eof", client.closeFields());
        }
    }
}
