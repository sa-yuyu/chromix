package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptValueBatchTest {
    @Test public void invalidRemovalDoesNotPublishEarlierChanges() throws Exception {
        var base = ScriptValueBatch.stored(new JSONObject().put("old", "{}"));
        assertThrows(IllegalArgumentException.class, () -> base.change(
                new JSONObject().put("new", "{}"), new JSONArray().put("old").put(1)));
        assertEquals(1, base.json().length());
        assertEquals("{}", base.json().getString("old"));
        assertEquals(5, base.totalBytes);
    }

    @Test public void noOpKeepsSnapshotAndReturnedJsonIsDetached() throws Exception {
        var base = ScriptValueBatch.empty().change(new JSONObject().put("a", "nInfinity"), null);
        base.json().put("a", "{}");
        assertSame(base, base.change(new JSONObject().put("a", "nInfinity"), new JSONArray().put("absent")));
        assertSame(base, base.change(new JSONObject().put("temp", "{}"), new JSONArray().put("temp").put("temp")));
        assertEquals("nInfinity", base.json().getString("a"));
    }

    @Test public void keyLimitAppliesAfterDeletesAndToWholeBackups() throws Exception {
        var full = new JSONObject();
        for (int i = 0; i < ScriptValues.MAX_KEYS; i++) full.put("key" + i, "{}");
        var base = ScriptValueBatch.stored(ScriptValues.validate(full));
        var extra = new JSONObject().put("extra", "{}");
        assertThrows(IllegalArgumentException.class, () -> base.change(extra, null));
        var swapped = base.change(extra, new JSONArray().put("key0"));
        assertEquals(ScriptValues.MAX_KEYS, swapped.json().length());
        assertTrue(swapped.json().has("extra"));
        assertFalse(swapped.json().has("key0"));
        full.put("extra", "{}");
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
        String prefix = "{\"value\":\"";
        String suffix = "\"}";
        int remaining = ScriptValues.MAX_TOTAL_BYTES - 3 - prefix.length() - suffix.length();
        String large = prefix + "a".repeat(remaining) + suffix;
        var data = new JSONObject().put("猫", large);
        var base = ScriptValueBatch.stored(data);
        assertEquals(ScriptValues.MAX_TOTAL_BYTES, base.totalBytes);
        assertSame(base, base.change(data, null));
        var extra = new JSONObject().put("a", "{}");
        assertThrows(IllegalArgumentException.class, () -> base.change(extra, null));
        assertEquals(3, base.change(extra, new JSONArray().put("猫")).totalBytes);
        data.put("a", "{}");
        assertThrows(IllegalArgumentException.class, () -> ScriptValues.validate(data));
    }
}
