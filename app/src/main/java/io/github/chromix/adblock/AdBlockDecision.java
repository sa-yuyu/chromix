// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Immutable view of the engine reply retained across asynchronous Fetch callbacks. */
public record AdBlockDecision(Action action, String reason, String rule, String rewriteUrl, String evaluatedUrl,
                       String redirectResource, String modifierStatus, List<Origin> origins,
                       boolean originsTruncated, List<Modifier> modifiers, boolean modifiersTruncated,
                       Response response) {
    enum Action { ALLOW, BLOCK, REWRITE, INVALID }

    record Origin(String source, String title, String resource, int line, String raw, boolean truncated) { }
    record Modifier(String rule, List<Origin> origins) {
        Modifier { origins = List.copyOf(origins); }
    }
    record Response(List<String> removeHeaders, List<String> csp, List<String> permissions) {
        Response {
            removeHeaders = List.copyOf(removeHeaders);
            csp = List.copyOf(csp);
            permissions = List.copyOf(permissions);
        }

        static Response from(JSONObject value) {
            return value == null ? null : new Response(strings(value.optJSONArray("removeHeaders")),
                    strings(value.optJSONArray("csp")), strings(value.optJSONArray("permissions")));
        }

        private static List<String> strings(JSONArray values) {
            if (values == null) return List.of();
            List<String> result = new ArrayList<>(values.length());
            for (int i = 0; i < values.length(); i++) result.add(values.optString(i).trim());
            return result;
        }
    }

    public AdBlockDecision {
        origins = List.copyOf(origins);
        modifiers = List.copyOf(modifiers);
    }

    static final AdBlockDecision ALLOW_NO_MATCH = allow("no-match");
    static final AdBlockDecision ALLOW_SITE_EXCEPTION = allow("site-exception");

    static AdBlockDecision allow(String reason) {
        return new AdBlockDecision(Action.ALLOW, reason, "", "", "", "", "", List.of(), false, List.of(), false, null);
    }

    public static AdBlockDecision from(JSONObject value) {
        Action action = switch (value.optString("action")) {
            case "allow" -> Action.ALLOW;
            case "block" -> Action.BLOCK;
            case "rewrite" -> Action.REWRITE;
            default -> Action.INVALID;
        };
        return new AdBlockDecision(action, value.optString("reason"), value.optString("rule"),
                value.optString("rewriteURL"), value.optString("evaluatedURL"), value.optString("redirectResource"),
                value.optString("modifierStatus"), origins(value), value.optBoolean("originsTruncated"),
                objects(value.optJSONArray("modifiers"), item -> new Modifier(item.optString("rule"), origins(item))),
                value.optBoolean("modifiersTruncated"), Response.from(value.optJSONObject("responseModifiers")));
    }

    private static List<Origin> origins(JSONObject value) {
        return objects(value.optJSONArray("origins"), item -> new Origin(item.optString("source"),
                item.optString("title"), item.optString("resource"), item.optInt("line"),
                item.optString("raw"), item.optBoolean("truncated")));
    }

    private static <T> List<T> objects(JSONArray array, Function<JSONObject, T> decode) {
        if (array == null) return List.of();
        List<T> result = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item != null) result.add(decode.apply(item));
        }
        return result;
    }
}
