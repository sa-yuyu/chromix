// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import org.json.JSONException;
import org.json.JSONObject;

/** Decode Page events on the owner's queue. Document and request state stay with the owner. */
public interface CdpFrameEvents {
    void frameAttached(String session, String id, String parent);
    void frameNavigated(String session, CdpFrame frame);
    void frameDetached(String session, String id, boolean swap);
    void withinDocument(String session, String id, String url);

    default boolean dispatchFrame(String session, String method, JSONObject params) throws JSONException {
        switch (method) {
            case "Page.frameAttached" -> frameAttached(session, params.getString("frameId"), params.getString("parentFrameId"));
            case "Page.frameNavigated" -> frameNavigated(session, CdpFrame.read(params.getJSONObject("frame"), ""));
            case "Page.frameDetached" -> frameDetached(session, params.getString("frameId"), "swap".equals(params.optString("reason")));
            case "Page.navigatedWithinDocument" -> withinDocument(session, params.getString("frameId"), params.getString("url"));
            default -> { return false; }
        }
        return true;
    }
}
