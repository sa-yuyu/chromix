package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptSnapshotTest {
    private JSONObject frame(String route, String status) throws Exception {
        return new JSONObject().put("id", "script").put("instances", 1).put("status", status)
                .put("runnable", "injected".equals(status)).put("error", "error".equals(status) ? route : "")
                .put("menus", new JSONArray().put(new JSONObject().put("id", "same").put("frame", route)));
    }

    @Test public void errorAndMenuRoutesSurviveRegardlessOfFrameOrder() throws Exception {
        for (boolean errorFirst : new boolean[]{true, false}) {
            JSONArray rows = new JSONArray().put(new JSONObject().put("id", "script").put("instances", 0));
            JSONObject error = frame("child", "error"), ok = frame("main", "injected");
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
}
