// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Immutable Page.Frame snapshot. The owning connection tracks liveness and session scope. */
public record CdpFrame(String id, String parent, String loader, String url, String securityOrigin) {
    public static CdpFrame read(JSONObject frame, String treeParent) {
        String url = frame.optString("url");
        if (url.indexOf('#') < 0) url += frame.optString("urlFragment");
        return new CdpFrame(frame.optString("id"), frame.optString("parentId", treeParent),
                frame.optString("loaderId"), url, frame.optString("securityOrigin"));
    }

    public static void walk(JSONObject tree, String parent, Consumer<CdpFrame> visitor) {
        if (tree == null) return;
        JSONObject raw = tree.optJSONObject("frame");
        if (raw == null) return;
        CdpFrame frame = read(raw, parent);
        if (frame.id.isEmpty()) return;
        visitor.accept(frame);
        JSONArray children = tree.optJSONArray("childFrames");
        if (children != null) for (int i = 0; i < children.length(); i++) {
            walk(children.optJSONObject(i), frame.id, visitor);
        }
    }

    public CdpFrame withUrl(String address) {
        return new CdpFrame(id, parent, loader, address, securityOrigin);
    }
}
