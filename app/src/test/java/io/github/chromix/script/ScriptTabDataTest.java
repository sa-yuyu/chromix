package io.github.chromix.script;

import org.json.JSONObject;
import org.junit.Test;
import java.util.ArrayList;
import static org.junit.Assert.*;

public final class ScriptTabDataTest {
    private static JSONObject value(int bytes) throws Exception {
        return new JSONObject().put("k", "x".repeat(bytes - 8));
    }

    @Test public void isolatesScriptsCopiesAndClosedTabs() throws Exception {
        ScriptTabData data = new ScriptTabData();
        Object a = new Object(), b = new Object();
        var original = new JSONObject().put("nested", new JSONObject().put("v", 1));
        data.save(a, "a", "first", original);
        original.getJSONObject("nested").put("v", 99);
        data.get(a, "a", "first").getJSONObject("nested").put("v", 88);
        assertEquals(1, data.get(a, "a", "first").getJSONObject("nested").getInt("v"));
        assertEquals(0, data.get(b, "b", "first").length());
        data.save(b, "b", "first", new JSONObject().put("v", 2));
        assertEquals(2, data.all("first").length());
        assertEquals(0, data.get(a, "a", "second").length());
        assertEquals(1, data.all("second").length());
        data.prune(tab -> tab == a, script -> true);
        assertEquals(0, data.all("second").length());
        assertEquals(1, data.all("first").length());
        assertEquals(2, data.all("first").getJSONObject("b").getInt("v"));
        assertEquals(0, new ScriptTabData().all("first").length());
        data.prune(tab -> false, script -> false);
        assertEquals(0, data.all("first").length());
        java.lang.ref.Reference.reachabilityFence(b);
    }

    @Test public void tabLimitAllowsReplacementAndReclaimsClosedSlot() throws Exception {
        ScriptTabData data = new ScriptTabData();
        ArrayList<Object> tabs = new ArrayList<>();
        for (int i = 0; i < 128; i++) {
            tabs.add(new Object());
            data.save(tabs.get(i), String.valueOf(i), "s", new JSONObject());
        }
        Object extra = new Object();
        assertThrows(IllegalArgumentException.class, () -> data.get(extra, "extra", "s"));
        data.save(tabs.get(1), "1", "s", value(10));
        assertEquals("xx", data.get(tabs.get(1), "1", "s").getString("k"));
        data.prune(tab -> tab == tabs.get(0), script -> true);
        data.get(extra, "extra", "s");
        assertEquals(128, data.all("s").length());
        java.lang.ref.Reference.reachabilityFence(tabs);
        java.lang.ref.Reference.reachabilityFence(extra);
    }

    @Test public void byteLimitsRejectAtomically() throws Exception {
        ScriptTabData data = new ScriptTabData();
        Object[] tabs = new Object[8];
        int size = 32 * 1024;
        for (int i = 0; i < tabs.length; i++) tabs[i] = new Object();
        data.save(tabs[0], "0", "s0", value(size));
        assertThrows(IllegalArgumentException.class, () -> data.save(tabs[0], "0", "s0", value(size + 1)));
        assertThrows(IllegalArgumentException.class, () -> data.save(tabs[0], "0", "s0",
                new JSONObject().put("k", "中".repeat(12000))));
        assertEquals(size - 8, data.get(tabs[0], "0", "s0").getString("k").length());
        for (int s = 0; s < 16; s++) {
            for (int i = 0; i < tabs.length; i++) data.save(tabs[i], String.valueOf(i), "s" + s, value(size));
            if (s == 0) {
                Object extra = new Object();
                assertThrows(IllegalArgumentException.class, () -> data.save(extra, "9", "s0", value(10)));
                assertEquals(tabs.length, data.all("s0").length());
                java.lang.ref.Reference.reachabilityFence(extra);
            }
        }
        assertThrows(IllegalArgumentException.class, () -> data.get(tabs[0], "0", "overflow"));
        assertEquals(0, data.all("overflow").length());
        data.save(tabs[0], "0", "s0", value(size - 2));
        assertEquals(0, data.get(tabs[0], "0", "overflow").length());
        java.lang.ref.Reference.reachabilityFence(tabs);
    }
}
