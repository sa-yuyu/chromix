package io.github.chromix.script;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class ScriptValuesTest {
    @Test public void confirmationsWaitForTheirRevisionAndNeverReplayExpiredOrCancelledWrites() {
        var sync = new ScriptValueSync();
        var first = new JSONObject();
        var second = new JSONObject();
        var expired = new JSONObject();
        var cancelled = new JSONObject();
        var replies = new java.util.ArrayList<JSONObject>();
        sync.awaitPublication(first, 5);
        sync.awaitPublication(second, 5);
        sync.awaitPublication(expired, 6);
        sync.awaitPublication(cancelled, 7);
        sync.publish(4, replies::add);
        assertTrue(replies.isEmpty());
        sync.publish(5, replies::add);
        assertEquals(java.util.List.of(first, second), replies);
        assertFalse(sync.expire(first));
        assertTrue(sync.expire(expired));
        var timeouts = new java.util.ArrayList<JSONObject>();
        sync.cancelPublication(timeouts::add);
        assertEquals(java.util.List.of(cancelled), timeouts);
        assertFalse(sync.awaitingPublication());
        sync.publish(7, replies::add);
        assertEquals(2, replies.size());
    }

    @Test public void keyLengthCountsCharactersRatherThanUtf8Bytes() throws Exception {
        assertEquals("{}", ScriptValues.validateEntry("键".repeat(1024), "{}"));
        assertThrows(IllegalArgumentException.class, () -> ScriptValues.validateEntry("键".repeat(1025), "{}"));
    }

    @Test public void undefinedIsNotADeletionOrNull() throws Exception {
        JSONObject before = new JSONObject().put("missing", "{}").put("k", "{\"value\":null}");
        JSONObject next = new JSONObject().put("k", "{}");
        JSONObject patch = ScriptValues.difference(before, next);
        assertSame(JSONObject.NULL, patch.get("missing"));
        assertEquals("{}", patch.getString("k"));
    }
}
