// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import java.util.concurrent.CompletableFuture;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockCosmeticsTest {
    @Test public void reconcileDoesNotRetireUnbootedWorldWhileFrameNavigatesFromOldLoader() throws Exception {
        AdBlockFrames frames = new AdBlockFrames();
        frames.tree(new JSONObject("{frame:{id:'root',url:'https://a.test/',loaderId:'L1'}}"));
        JSONObject config = new JSONObject().put("enabled", true);
        AdBlockCosmetics cosmetics = new AdBlockCosmetics(
                null, frames, () -> null, () -> config, Runnable::run,
                (u, s, a) -> CompletableFuture.completedFuture(new JSONObject()));

        // Navigation to L2 starts: frames.documentUrl("root") becomes "" while frames.loader("root") is still "L1".
        JSONObject startNav = new JSONObject(
                "{requestId:'nav2',frameId:'root',loaderId:'L2',type:'Document'}");
        frames.event("Network.requestWillBeSent", startNav);
        assertEquals("", frames.documentUrl("root"));
        assertEquals("L1", frames.loader("root"));

        // New isolated world created for L2 before Page.frameNavigated commits.
        JSONObject created = new JSONObject()
                .put("context", new JSONObject()
                        .put("id", 7)
                        .put("uniqueId", "u7")
                        .put("name", cosmetics.worldName())
                        .put("auxData", new JSONObject()
                                .put("isDefault", false)
                                .put("type", "isolated")
                                .put("frameId", "root")));
        cosmetics.event("Runtime.executionContextCreated", created);
        assertTrue(cosmetics.hasDocument(7));
        assertEquals("", cosmetics.documentLoader(7));

        // Intervening frame/network events trigger reconcile() while old loader L1 is still recorded.
        cosmetics.event("Page.frameStartedLoading", new JSONObject().put("frameId", "root"));
        cosmetics.event("Network.requestWillBeSent", new JSONObject(
                "{requestId:'s1',frameId:'root',loaderId:'L2',type:'Script'}"));
        assertTrue("newly created world must not be retired before commit", cosmetics.hasDocument(7));
        assertEquals("", cosmetics.documentLoader(7));

        // Page.frameNavigated commits L2: world adopts L2 and remains alive.
        JSONObject committed = new JSONObject(
                "{frame:{id:'root',url:'https://b.test/',loaderId:'L2'}}");
        frames.event("Page.frameNavigated", committed);
        cosmetics.event("Page.frameNavigated", committed);
        assertTrue(cosmetics.hasDocument(7));
        assertEquals("L2", cosmetics.documentLoader(7));

        // Once bound to L2, a subsequent navigation to L3 must retire the world.
        JSONObject next = new JSONObject(
                "{frame:{id:'root',url:'https://c.test/',loaderId:'L3'}}");
        frames.event("Page.frameNavigated", next);
        cosmetics.event("Page.frameNavigated", next);
        assertFalse(cosmetics.hasDocument(7));
    }

    @Test public void reconcileStillRetiresUnbootedWorldWhenFrameDetaches() throws Exception {
        AdBlockFrames frames = new AdBlockFrames();
        frames.tree(new JSONObject("{frame:{id:'root',url:'https://a.test/',loaderId:'L1'}}"));
        frames.event("Page.frameAttached", new JSONObject("{frameId:'child',parentFrameId:'root'}"));
        JSONObject config = new JSONObject().put("enabled", true);
        AdBlockCosmetics cosmetics = new AdBlockCosmetics(
                null, frames, () -> null, () -> config, Runnable::run,
                (u, s, a) -> CompletableFuture.completedFuture(new JSONObject()));

        cosmetics.event("Runtime.executionContextCreated", new JSONObject()
                .put("context", new JSONObject()
                        .put("id", 9)
                        .put("uniqueId", "u9")
                        .put("name", cosmetics.worldName())
                        .put("auxData", new JSONObject()
                                .put("isDefault", false)
                                .put("type", "isolated")
                                .put("frameId", "child"))));
        assertTrue(cosmetics.hasDocument(9));

        JSONObject detached = new JSONObject("{frameId:'child',reason:'remove'}");
        frames.event("Page.frameDetached", detached);
        cosmetics.event("Page.frameDetached", detached);
        assertFalse(cosmetics.hasDocument(9));
    }

    @Test public void cssTextSkipsBlankEntriesAndDisabledPlans() {
        assertEquals("", AdBlockCosmetics.cssText(new JSONArray(), true));
        assertEquals("", AdBlockCosmetics.cssText(new JSONArray().put(""), true));
        assertEquals("", AdBlockCosmetics.cssText(new JSONArray().put("   \n\t "), true));
        assertEquals("", AdBlockCosmetics.cssText(new JSONArray().put(".ad{display:none!important}"), false));
        assertEquals(".ad{display:none!important}\n",
                AdBlockCosmetics.cssText(new JSONArray().put("").put(".ad{display:none!important}").put("  "), true));
    }
}
