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

    @Test public void taggedValuesRoundTripWithoutChangingSerializedData() throws Exception {
        for (String value : new String[]{"s", "s中文", "n-1.2e-6", "n0", "btrue", "bfalse", "onull",
                "o{\"path\":\"a/b\",\"n\":0.00001}", "o[0,false,null]", "nNaN", "nInfinity", "n-Infinity"}) {
            assertEquals(value, ScriptValues.validate(new JSONObject().put("key", value)).getString("key"));
        }
        for (String value : new String[]{"n", "n1e999", "b1", "o{}junk", "o1", "x"}) {
            assertThrows(IllegalArgumentException.class, () -> ScriptValues.validateEntry("key", value));
        }
    }

    @Test public void undefinedClearsTheKeyAndNullRemainsAValue() throws Exception {
        JSONObject before = new JSONObject().put("k", "{\"value\":7}");
        JSONObject next = ScriptValueBatch.stored(before).change(
                new JSONObject().put("k", "{}").put("other", "{\"value\":null}"), null).json();
        JSONObject patch = ScriptValues.difference(before, next);
        assertSame(JSONObject.NULL, patch.get("k"));
        assertEquals("{\"value\":null}", patch.getString("other"));
        assertFalse(ScriptValues.validate(new JSONObject().put("k", "{}")).has("k"));
        assertFalse(ScriptValueBatch.stored(new JSONObject().put("k", "{}")).json().has("k"));
    }
}
