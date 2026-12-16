package io.github.chromix.script;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class ScriptValuesTest {
    @Test public void keyCountAndLengthIncludeTheBoundary() throws Exception {
        JSONObject values = new JSONObject();
        for (int i = 0; i < 1024; i++) values.put("key" + i, "{}");
        ScriptValues.validate(values);
        values.put("extra", "{}");
        assertThrows(IllegalArgumentException.class, () -> ScriptValues.validate(values));
        assertEquals("{}", ScriptValues.validateEntry("键".repeat(1024), "{}"));
        assertThrows(IllegalArgumentException.class, () -> ScriptValues.validateEntry("键".repeat(1025), "{}"));
    }

    @Test public void quotaUsesNormalizedUtf8BytesIncludingKey() throws Exception {
        String key = "键😀";
        String empty = "{\"value\":\"\"}";
        int size = 8 * 1024 * 1024 - 7 - empty.length();
        String encoded = new JSONObject().put("value", "x".repeat(size)).toString();
        JSONObject values = new JSONObject().put(key, encoded);
        assertEquals(8 * 1024 * 1024, ScriptValues.entryBytes(key, encoded));
        ScriptValues.validate(values);
        values.put(key + "x", values.remove(key));
        assertThrows(IllegalArgumentException.class, () -> ScriptValues.validate(values));
    }

    @Test public void undefinedIsNotADeletionOrNull() throws Exception {
        JSONObject before = new JSONObject().put("missing", "{}").put("k", "{\"value\":null}");
        JSONObject next = new JSONObject().put("k", "{}");
        JSONObject patch = ScriptValues.difference(before, next);
        assertSame(JSONObject.NULL, patch.get("missing"));
        assertEquals("{}", patch.getString("k"));
    }
}
