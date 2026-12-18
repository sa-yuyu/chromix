package io.github.chromix.script;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class ScriptValuesTest {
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
