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

    @Test public void manySmallKeysRoundTripAndCanStillBeUpdatedAndRemoved() throws Exception {
        var data = new JSONObject();
        for (int i = 0; i < 100_000; i++) data.put("k" + i, "btrue");
        var base = ScriptValueBatch.stored(ScriptValues.validate(data));
        assertEquals(100_000, base.json().length());
        var next = base.change(new JSONObject().put("k3", "bfalse").put("new", "nNaN")
                .put("k4", "{}"), new JSONArray().put("k5").put("k5"));
        JSONObject saved = next.json();
        assertEquals(99_999, saved.length());
        assertEquals("bfalse", saved.getString("k3"));
        assertEquals("nNaN", saved.getString("new"));
        assertFalse(saved.has("k4"));
        assertFalse(saved.has("k5"));
        assertEquals("btrue", base.json().getString("k3"));
        assertEquals(next.totalBytes, ScriptValueBatch.stored(saved).totalBytes);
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
