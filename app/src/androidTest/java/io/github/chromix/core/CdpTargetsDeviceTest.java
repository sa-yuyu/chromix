// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import android.test.AndroidTestCase;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public final class CdpTargetsDeviceTest extends AndroidTestCase {
    public void testDetachedSubtreeUsesChildSessionNotTargetId() throws Exception {
        var params = new JSONObject().put("sessionId", "a").put("waitingForDebugger", true)
                .put("targetInfo", new JSONObject().put("type", "iframe").put("targetId", "frame"));
        var child = CdpTargets.attached("root", params);
        assertTrue(child.iframe() && child.paused());
        var nested = CdpTargets.attached("a", new JSONObject().put("sessionId", "b"));
        var worker = CdpTargets.attached("b", new JSONObject().put("sessionId", "w"));
        var sibling = CdpTargets.attached("root", new JSONObject().put("sessionId", "c"));
        var targets = List.of(worker, nested, sibling, child);
        String id = CdpTargets.detached("Target.detachedFromTarget", "root", params);
        assertEquals("a", id);
        assertEquals(id, CdpTargets.detached("Inspector.detached", "a", new JSONObject()));
        assertEquals(Set.of("a", "b", "w"), CdpTargets.subtree(id, targets));
        assertTrue(CdpTargets.subtree("", targets).isEmpty());
        assertNull(CdpTargets.attached("root", new JSONObject()));
    }

    public void testTreeParentAndSameDocumentIdentity() throws Exception {
        var child = new JSONObject().put("id", "b").put("loaderId", "doc")
                .put("url", "https://example.test/#x").put("urlFragment", "#x");
        var root = new JSONObject().put("id", "a").put("parentId", "remote")
                .put("url", "https://example.test/").put("urlFragment", "#y");
        var tree = new JSONObject().put("frame", root).put("childFrames",
                new JSONArray().put(new JSONObject().put("frame", child)));
        List<CdpFrame> frames = new ArrayList<>();
        CdpFrame.walk(tree, "", frames::add);
        assertEquals(2, frames.size());
        assertEquals("remote", frames.get(0).parent());
        assertEquals("https://example.test/#y", frames.get(0).url());
        assertEquals("a", frames.get(1).parent());
        assertEquals("https://example.test/#x", frames.get(1).url());
        var updated = frames.get(1).withUrl("https://example.test/#z");
        assertEquals("doc", updated.loader());
        assertEquals("https://example.test/#z", updated.url());
    }
}
