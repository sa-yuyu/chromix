package io.github.chromix.adblock;

import android.test.AndroidTestCase;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.DevToolsWire;
import io.github.chromix.core.ScriptDevTools;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

/** Exercise the session and real frame writer with controlled replies, without a Chrome socket. */
public final class FetchReleaseDeviceTest extends AndroidTestCase {
    private static Object field(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    private void check(Throwable firstError, boolean fallback, boolean close) throws Exception {
        AtomicInteger frames = new AtomicInteger();
        ByteArrayOutputStream output = new ByteArrayOutputStream() {
            @Override public void flush() { frames.incrementAndGet(); }
        };
        var constructor = ScriptDevTools.class.getDeclaredConstructor(DevToolsWire.class);
        constructor.setAccessible(true);
        try (ScriptDevTools client = constructor.newInstance(new DevToolsWire(null, output))) {
            AdBlockSession session = new AdBlockSession(1, () -> null, () -> null, null, null, null, null);
            Field cdp = AdBlockSession.class.getDeclaredField("cdp");
            cdp.setAccessible(true);
            cdp.set(session, client);
            ExecutorService loop = (ExecutorService) field(session, "loop");
            try {
                Method release = AdBlockSession.class.getDeclaredMethod("release", String.class, String.class,
                        JSONObject.class, int.class, boolean.class);
                release.setAccessible(true);
                release.invoke(session, "", "Fetch.continueResponse", new JSONObject().put("requestId", "r")
                        .put("responseCode", 200), 3000, true);
                Map<?, ?> pending = (Map<?, ?>) field(client, "pending");
                for (int i = 1; i <= (fallback ? 2 : 1); i++) {
                    for (int n = 0; n < 200 && frames.get() < i; n++) Thread.sleep(5);
                    assertEquals(i, frames.get());
                    Object item = pending.remove(i);
                    assertNotNull(item);
                    CompletableFuture<?> result = (CompletableFuture<?>) field(item, "result");
                    result.completeExceptionally(i == 1 ? firstError : new TimeoutException());
                    loop.submit(() -> {}).get(2, TimeUnit.SECONDS);
                }
                assertEquals(close, (boolean) field(session, "closed"));
                assertTrue(pending.isEmpty());
                assertEquals(fallback ? 2 : 1, frames.get());
            } finally { session.close(); session.awaitClosed(); }
        }
    }

    public void testRejectedParametersFallbackOnceAndObserveFailure() throws Exception {
        check(new CdpErrors.ProtocolException(-32602, "Invalid parameters"), true, true);
    }
    public void testUncertainResponseIsNotRetried() throws Exception { check(new TimeoutException(), false, true); }
    public void testDetachedSessionIsNotRetried() throws Exception { check(new CdpErrors.SessionDetachedException(), false, false); }
    public void testInvalidInterceptionIsNotRetried() throws Exception {
        check(new CdpErrors.ProtocolException(-32602, "Invalid InterceptionId."), false, false);
    }
    public void testMissingMethodIsNotAStaleRequest() throws Exception {
        check(new CdpErrors.ProtocolException(-32601, "Method not found"), false, true);
    }
}
