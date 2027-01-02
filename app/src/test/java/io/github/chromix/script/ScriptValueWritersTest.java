// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import static io.github.chromix.script.ScriptPreparationState.NONE;
import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Test;

public final class ScriptValueWritersTest {
    private final ScriptValueWriters writers = new ScriptValueWriters();
    private final ScriptEngine.Instance first = new ScriptEngine.Instance(null, null, "", true);
    private final ScriptEngine.Instance second = new ScriptEngine.Instance(null, null, "", true);
    private final List<JSONObject> cancelled = new ArrayList<>();
    private record Delivery(ScriptEngine.Instance writer, JSONObject reply) {}
    private final List<Delivery> delivered = new ArrayList<>();

    private boolean publish(ScriptPreparationState state, long installed) {
        return writers.publish(state, installed, cancelled::add, (writer, reply) -> {
            assertSame(reply, cancelled.get(cancelled.size() - 1));
            delivered.add(new Delivery(writer, reply));
        });
    }

    @Test public void coalescesPostsButKeepsConfirmationsInRevisionOrderPerFrame() {
        var a = new JSONObject();
        var b = new JSONObject();
        var c = new JSONObject();
        assertTrue(writers.await(first, "shared", a, 4));
        assertFalse(writers.await(second, "shared", b, 4));
        assertFalse(writers.await(first, "shared", c, 5));
        assertTrue(publish(NONE, 3));
        assertTrue(delivered.isEmpty());
        assertTrue(publish(NONE, 4));
        assertEquals(List.of(new Delivery(first, a), new Delivery(second, b)), delivered);
        assertFalse(writers.expire(first, a));
        assertTrue(first.values.awaitingPublication());
        assertFalse(second.values.awaitingPublication());
        assertFalse(publish(NONE, 5));
        assertEquals(new Delivery(first, c), delivered.get(2));
        assertEquals(List.of(a, b, c), cancelled);
        assertTrue(writers.isEmpty());
        assertTrue(writers.await(second, "shared", new JSONObject(), 6));
    }

    @Test public void failedWriterDoesNotBlockHealthyFramesOrTriggerPrematureRetry() {
        var failed = new ScriptPreparationState(Set.of("broken"), "dependency", 1, 500, true);
        var a = new JSONObject();
        var b = new JSONObject();
        writers.await(first, "broken", a, 4);
        writers.await(second, "healthy", b, 5);
        boolean healthy = publish(failed, 4);
        assertTrue(healthy);
        assertFalse(failed.shouldRefreshForWriters(healthy, 400, 399));
        assertTrue(failed.shouldRefreshForWriters(healthy, 400, 400));
        healthy = publish(failed, 5);
        assertFalse(healthy);
        assertEquals(List.of(new Delivery(second, b)), delivered);
        assertFalse(writers.isEmpty());
        assertFalse(failed.shouldRefreshForWriters(healthy, 0, 499));
        assertTrue(failed.shouldRefreshForWriters(healthy, 0, 500));
        assertFalse(failed.shouldRefreshForWriters(healthy, 501, 500));
        assertFalse(publish(NONE, 5));
        assertEquals(List.of(b, a), cancelled);
        assertTrue(writers.isEmpty());
    }

    @Test public void timeoutRetiresOnlyTheExactReplyAndNeverConfirmsItAgain() {
        var a = new JSONObject();
        var b = new JSONObject();
        writers.await(first, "one", a, 1);
        writers.await(first, "one", b, 2);
        assertFalse(writers.expire(second, a));
        assertTrue(writers.expire(first, a));
        assertFalse(writers.expire(first, a));
        assertFalse(writers.isEmpty());
        assertFalse(publish(NONE, 2));
        assertEquals(List.of(new Delivery(first, b)), delivered);
        assertEquals(List.of(b), cancelled);
        var last = new JSONObject();
        writers.await(first, "one", last, 3);
        assertTrue(writers.expire(first, last));
        assertTrue(writers.isEmpty());
    }

    @Test public void lateTimeoutAfterDisconnectCannotRetireTheReplacementInstance() {
        var old = new JSONObject();
        var replacement = new JSONObject();
        writers.await(first, "same", old, 7);
        writers.cancelAll(cancelled::add);
        assertTrue(writers.await(second, "same", replacement, 7));
        assertFalse(writers.expire(first, old));
        writers.cancel(first, cancelled::add);
        assertTrue(second.values.awaitingPublication());
        assertFalse(publish(NONE, 7));
        assertEquals(List.of(new Delivery(second, replacement)), delivered);
        assertEquals(List.of(old, replacement), cancelled);
        assertTrue(writers.isEmpty());
    }

    @Test public void stopAndDisposalCancelOnlyOutstandingTimeoutsEvenForFailedWriters() {
        var a = new JSONObject();
        var b = new JSONObject();
        var c = new JSONObject();
        var failed = new ScriptPreparationState(Set.of("shared"), "dependency", 1, Long.MAX_VALUE, false);
        writers.await(first, "shared", a, 1);
        writers.await(second, "shared", b, 2);
        writers.await(second, "shared", c, 3);
        assertFalse(publish(failed, 3));
        assertFalse(failed.shouldRefreshForWriters(false, 0, Long.MAX_VALUE));
        writers.cancel(first, cancelled::add);
        writers.cancel(first, cancelled::add);
        assertEquals(List.of(a), cancelled);
        assertTrue(second.values.awaitingPublication());
        writers.cancelAll(cancelled::add);
        writers.cancelAll(cancelled::add);
        assertEquals(List.of(a, b, c), cancelled);
        assertFalse(first.values.awaitingPublication());
        assertFalse(second.values.awaitingPublication());
        assertFalse(writers.expire(second, b));
        assertFalse(publish(NONE, 3));
        assertTrue(delivered.isEmpty());
        assertTrue(writers.isEmpty());
    }
}
