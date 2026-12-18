package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptSnapshotTest {
    private JSONObject frame(String route, String status, boolean runnable) throws Exception {
        return new JSONObject().put("id", "script").put("instances", 1).put("status", status)
                .put("runnable", runnable).put("error", "error".equals(status) ? route : "")
                .put("menus", new JSONArray().put(new JSONObject().put("id", "same").put("frame", route)));
    }

    @Test public void errorAndMenuRoutesSurviveRegardlessOfFrameOrder() throws Exception {
        for (boolean errorFirst : new boolean[]{true, false}) {
            JSONArray rows = new JSONArray().put(new JSONObject().put("id", "script").put("instances", 0));
            JSONObject error = frame("child", "error", true), ok = frame("main", "injected", true);
            ScriptSnapshot.merge(rows, errorFirst ? error : ok);
            ScriptSnapshot.merge(rows, errorFirst ? ok : error);
            assertEquals(1, rows.length());
            JSONObject merged = rows.getJSONObject(0);
            assertEquals(2, merged.getInt("instances"));
            assertTrue(merged.getBoolean("runnable"));
            assertEquals("error", merged.getString("status"));
            assertEquals("child", merged.getString("error"));
            JSONArray menus = merged.getJSONArray("menus");
            assertEquals(2, menus.length());
            assertNotEquals(menus.getJSONObject(0).getString("frame"), menus.getJSONObject(1).getString("frame"));
        }
    }

    @Test public void disabledFramesKeepTheirStatusButOfferNoCommands() throws Exception {
        for (boolean disabledFirst : new boolean[]{true, false}) {
            JSONArray rows = new JSONArray();
            if (disabledFirst) rows.put(new JSONObject().put("id", "script").put("instances", 0));
            JSONObject disabled = frame("main", "injected", false);
            JSONObject enabled = frame("child", "injected", true);
            ScriptSnapshot.merge(rows, disabledFirst ? disabled : enabled);
            if (disabledFirst) assertEquals(0, rows.getJSONObject(0).getJSONArray("menus").length());
            ScriptSnapshot.merge(rows, disabledFirst ? enabled : disabled);
            JSONObject merged = rows.getJSONObject(0);
            assertEquals(2, merged.getInt("instances"));
            assertTrue(merged.getBoolean("runnable"));
            JSONArray menus = merged.getJSONArray("menus");
            assertEquals(1, menus.length());
            assertEquals("child", menus.getJSONObject(0).getString("frame"));
        }
    }
}
