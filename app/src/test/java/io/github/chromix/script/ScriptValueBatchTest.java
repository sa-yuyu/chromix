package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptValueBatchTest {
    @Test public void invalidRemovalDoesNotPublishEarlierChanges() throws Exception {
        var base = ScriptValueBatch.stored(new JSONObject().put("old", "nNaN"));
        assertThrows(IllegalArgumentException.class, () -> base.change(
                new JSONObject().put("new", "nInfinity"), new JSONArray().put("old").put(1)));
        assertEquals(1, base.json().length());
        assertEquals("nNaN", base.json().getString("old"));
        assertEquals(7, base.totalBytes);
    }

    @Test public void noOpKeepsSnapshotAndReturnedJsonIsDetached() throws Exception {
        var base = ScriptValueBatch.empty().change(new JSONObject().put("a", "nInfinity"), null);
        base.json().put("a", "{}");
        assertSame(base, base.change(new JSONObject().put("a", "nInfinity"), new JSONArray().put("absent")));
        assertSame(base, base.change(new JSONObject().put("temp", "nNaN"), new JSONArray().put("temp").put("temp")));
        assertSame(base, base.change(new JSONObject().put("missing", "{}"), null));
        assertEquals("nInfinity", base.json().getString("a"));
    }

    @Test public void keyLimitAppliesAfterDeletesAndToWholeBackups() throws Exception {
        var full = new JSONObject();
        for (int i = 0; i < 1024; i++) full.put("key" + i, "nNaN");
        var base = ScriptValueBatch.stored(ScriptValues.validate(full));
        var extra = new JSONObject().put("extra", "nNaN");
        assertThrows(IllegalArgumentException.class, () -> base.change(extra, null));
        var swapped = base.change(extra, new JSONArray().put("key0"));
        assertEquals(1024, swapped.json().length());
        assertTrue(swapped.json().has("extra"));
        assertFalse(swapped.json().has("key0"));
        var reset = base.change(extra.put("key0", "{}"), new JSONArray());
        assertEquals(swapped.totalBytes, reset.totalBytes);
        assertFalse(reset.json().has("key0"));
        full.put("extra", "nNaN");
        assertThrows(IllegalArgumentException.class, () -> ScriptValues.validate(full));
    }

    @Test public void unicodeReplacementAndReloadUseTheSameEncodedSize() throws Exception {
        var first = new JSONObject().put("猫", "{\"value\":\"🙂\"}");
        var base = ScriptValueBatch.empty().change(first, null);
        assertEquals(19, base.totalBytes);
        var next = base.change(new JSONObject().put("猫", "nNaN"), null);
        assertEquals(7, next.totalBytes);
        assertEquals(next.totalBytes, ScriptValueBatch.stored(next.json()).totalBytes);
        assertEquals(0, next.change(null, new JSONArray().put("猫")).totalBytes);
    }

    @Test public void byteLimitCountsUtf8AndAllowsAnEqualSizeReplacement() throws Exception {
        String key = "键😀"; // 7 UTF-8 bytes
        int limit = 8 * 1024 * 1024;
        String small = "{\"value\":1}";
        int padding = limit - 7 - "{\"value\":\"\"}".length() - 1 - small.length();
        var data = new JSONObject().put(key, "{\"value\":\"" + "x".repeat(padding) + "\"}").put("k", small);
        var base = ScriptValueBatch.stored(ScriptValues.validate(data));
        assertEquals(limit, base.totalBytes);
        var replaced = base.change(new JSONObject().put("k", "{\"value\":2}"), null);
        assertEquals(limit, replaced.totalBytes);
        assertEquals("{\"value\":2}", replaced.json().getString("k"));
        var extra = new JSONObject().put("a", "nNaN");
        assertThrows(IllegalArgumentException.class, () -> base.change(extra, null));
        assertEquals(limit - 1 - small.length() + 5, base.change(extra, new JSONArray().put("k")).totalBytes);
        data.put(key + "x", data.remove(key));
        assertThrows(IllegalArgumentException.class, () -> ScriptValues.validate(data));
    }
}
