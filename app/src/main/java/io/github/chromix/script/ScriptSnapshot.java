package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONException;

/** Combines per-frame script state without losing errors or menu routing. */
final class ScriptSnapshot {
    private ScriptSnapshot() {}

    static void merge(JSONArray list, JSONObject incoming, int limit) throws JSONException {
        // Eligibility belongs to the command's frame, even when another frame can run the script.
        if (!incoming.optBoolean("runnable")) incoming.put("menus", new JSONArray()).put("menuCount", 0);
        for (int i = 0; i < list.length(); i++) {
            JSONObject previous = list.getJSONObject(i);
            if (!incoming.getString("id").equals(previous.optString("id"))) continue;
            if (previous.optInt("instances") == 0) { list.put(i, incoming); return; }
            previous.put("instances", previous.optInt("instances") + incoming.optInt("instances"));
            previous.put("runnable", previous.optBoolean("runnable") || incoming.optBoolean("runnable"));
            // An error in any frame stays visible; do not hide it behind another successful instance.
            if ("error".equals(incoming.optString("status"))) {
                previous.put("status", "error").put("error", incoming.optString("error"));
            } else if (!"error".equals(previous.optString("status")) && "injected".equals(incoming.optString("status"))) {
                previous.put("status", "injected");
            }
            JSONArray menus = incoming.getJSONArray("menus"), destination = previous.getJSONArray("menus");
            previous.put("menuCount", previous.getInt("menuCount") + incoming.getInt("menuCount"));
            // Each frame supplied its own prefix. Only the first 'limit' rows in frame order are visible.
            for (int j = 0; j < menus.length() && destination.length() < limit; j++) destination.put(menus.get(j));
            return;
        }
        list.put(incoming);
    }
}
