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

public final class ScriptDevToolsTest {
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
                try (ScriptDevTools client = new ScriptDevTools(wire)) {
                    client.read();
                    client.close("target_closed");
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
            try (ScriptDevTools client = new ScriptDevTools(new DevToolsWire(null, output))) {
                CompletableFuture<?> first = client.commandAsync("child", "Page.addScriptToEvaluateOnNewDocument",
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
}
