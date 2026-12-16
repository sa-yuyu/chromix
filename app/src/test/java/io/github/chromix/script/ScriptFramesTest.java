package io.github.chromix.script;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptFramesTest {
    private ScriptFrames fixture() {
        ScriptFrames frames = new ScriptFrames();
        frames.navigate("top", "", "t1", "https://top.test/", true);
        frames.created("", 1, "top");
        frames.context("", 1).document.timeOrigin = 10d;
        return frames;
    }

    @Test public void lateParentSnapshotCannotReplaceCommittedNestedOopif() {
        ScriptFrames frames = fixture();
        frames.navigate("outer", "cross", "top", "c1", "https://cross.test/", false);
        frames.navigate("inner", "nested", "cross", "n1", "https://top.test/nested", false);
        frames.seedChild("outer", "nested", "cross", "blank", "about:blank");
        frames.detached("outer", "nested", false);
        frames.created("inner", 1, "nested");
        ScriptFrames.Context ctx = frames.context("inner", 1);
        assertTrue(frames.belongs(ctx, 10));
        assertEquals("inner", ctx.document.session);
        assertEquals("https://top.test/nested", ctx.document.url);
        frames.seedChild("", "nested", "cross", "n1", "about:blank");
        assertEquals("https://top.test/nested", ctx.document.url);
        frames.navigate("inner", "nested", "cross", "n1", "https://top.test/nested", false);
        assertTrue(frames.live(ctx));
        frames.navigate("outer", "nested", "cross", "n2", "https://cross.test/back", false);
        assertFalse(frames.live(ctx));
    }

    @Test public void parentSnapshotStillSeedsLocalChildren() {
        ScriptFrames frames = fixture();
        frames.seedChild("", "same", "top", "s1", "https://top.test/frame");
        frames.created("", 2, "same");
        assertTrue(frames.belongs(frames.context("", 2), 10));
    }

    @Test public void contextIdsAreScopedToTargetsAndDocuments() {
        ScriptFrames frames = fixture();
        frames.attached("child", "top");
        frames.navigate("child", "", "c1", "https://child.test/", false);
        frames.created("iframe", 1, "child");
        ScriptFrames.Context child = frames.context("iframe", 1), top = frames.context("", 1);
        assertNotSame(top, child);
        assertTrue(frames.belongs(child, 10));
        assertFalse(frames.belongs(child, 11));
        frames.destroyed("iframe", 1);
        assertFalse(frames.live(child));
        assertTrue(frames.live(top));
        frames.created("iframe", 1, "child");
        assertFalse(frames.live(child)); // A reused numeric ID cannot revive an old RemoteObject.
    }

    @Test public void frameNavigationRevokesOnlyThatDocument() {
        ScriptFrames frames = fixture();
        frames.navigate("child", "top", "c1", "https://child.test/a", false);
        frames.created("", 2, "child");
        ScriptFrames.Context child = frames.context("", 2);
        frames.withinDocument("child", "https://child.test/a#next");
        assertTrue(frames.live(child));
        assertEquals("https://child.test/a#next", child.document.url);
        frames.navigate("child", "top", "c2", "https://child.test/b", false);
        assertFalse(frames.live(child));
        assertTrue(frames.live(frames.context("", 1)));
    }

    @Test public void rootNavigationRevokesEveryOldDescendant() {
        ScriptFrames frames = fixture();
        frames.navigate("child", "top", "c1", "https://child.test/", false);
        frames.created("iframe", 1, "child");
        ScriptFrames.Context child = frames.context("iframe", 1);
        frames.navigate("top", "", "t2", "https://top.test/again", true);
        assertFalse(frames.live(child));
        assertFalse(frames.belongs(child, 10));
    }

    @Test public void detachedNestedFramesAndTargetSwapKeepNoOldAuthority() {
        ScriptFrames frames = fixture();
        frames.navigate("child", "top", "c1", "https://child.test/", false);
        frames.navigate("nested", "child", "n1", "https://nested.test/", false);
        frames.created("a", 1, "child"); frames.created("b", 1, "nested");
        ScriptFrames.Context child = frames.context("a", 1), nested = frames.context("b", 1);
        frames.detached("child", false);
        assertFalse(frames.live(child)); assertFalse(frames.live(nested));
        frames.created("new", 1, "child");
        assertTrue(frames.belongs(frames.context("new", 1), 10));
        frames.detached("child", true);
        frames.created("new", 2, "nested");
        assertNull(frames.context("new", 2));
        assertTrue(frames.live(frames.context("", 1)));
    }

    @Test public void parentNavigationRevokesNestedDocumentsBeforeDetachArrives() {
        ScriptFrames frames = fixture();
        frames.navigate("child", "top", "c1", "https://child.test/", false);
        frames.navigate("nested", "child", "n1", "https://nested.test/", false);
        frames.created("nested-target", 1, "nested");
        ScriptFrames.Context nested = frames.context("nested-target", 1);
        assertTrue(frames.live(nested));
        frames.navigate("child", "top", "c2", "https://child.test/next", false);
        assertFalse(frames.live(nested));
    }

    @Test public void unknownFramesCannotBorrowTheTopDocument() {
        ScriptFrames frames = fixture();
        frames.created("foreign", 1, "missing");
        assertNull(frames.context("foreign", 1));
        frames.navigate("orphan", "missing", "x1", "https://other.test/", false);
        frames.created("foreign", 2, "orphan");
        assertFalse(frames.belongs(frames.context("foreign", 2), 10));
    }
    @Test public void lateDestroyCannotRemoveReusedContextId() {
        ScriptFrames frames = fixture();
        frames.created("", 2, "top", "old");
        ScriptFrames.Context old = frames.context("", 2);
        frames.created("", 2, "top", "new");
        ScriptFrames.Context next = frames.context("", 2);
        frames.destroyed("", 2, "old");
        assertFalse(frames.live(old)); assertTrue(frames.live(next));
        frames.destroyed("other-session", 2, "new");
        assertTrue(frames.live(next));
        frames.destroyed("", -1, "new"); // Modern CDP can identify a world without the deprecated numeric field.
        assertFalse(frames.live(next));
    }

    @Test public void legacyDestroyStillRemovesNumericContext() {
        ScriptFrames frames = fixture();
        frames.created("", 2, "top", "unique");
        frames.destroyed("", 2, "");
        assertNull(frames.context("", 2));
    }

    @Test public void outOfOrderNestedOopifLinksWhenParentAppearsWithoutRevivingReplacedParents() {
        ScriptFrames frames = fixture();
        // Nested OOPIF frame arrives before its cross-origin parent frame.
        frames.navigate("nested", "cross", "n1", "https://nested.test/", false);
        frames.created("s-nested", 1, "nested", "u-nested");
        ScriptFrames.Context nested = frames.context("s-nested", 1);
        assertFalse(frames.live(nested));

        // First appearance of parent frame links the previously-orphaned nested child.
        frames.navigate("cross", "top", "c1", "https://cross.test/", false);
        assertTrue(frames.live(nested));
        assertTrue(frames.belongs(nested, 10));

        // Navigating the existing parent still revokes the old nested child.
        frames.navigate("cross", "top", "c2", "https://cross.test/next", false);
        assertFalse(frames.live(nested));
    }

    @Test public void crossSiteForwardKeepsOutgoingContextsWhenIncomingIdsAreReplayedEarly() {
        ScriptFrames frames = fixture();
        frames.created("", 3, "top", "world-a");
        ScriptFrames.Context a = frames.context("", 3);
        frames.clearSession("");
        assertFalse(frames.navigate("top", "", "t2", "https://other.test/", true));
        frames.assignTopTimeOrigin(20);
        frames.created("", 3, "top", "world-b");
        ScriptFrames.Context b = frames.context("", 3);

        // On a cross-process history traversal Chrome replays the incoming worlds
        // between executionContextsCleared and frameNavigated on the same target.
        frames.clearSession("");
        frames.created("", 3, "top", "world-a");
        frames.created("", 4, "top", "incoming-only");
        assertNull(frames.observedContext("", 3));
        assertNull(frames.observedContext("", 4));
        assertTrue(frames.navigate("top", "", "t1", "https://top.test/", true));
        assertSame(a, frames.context("", 3));
        assertTrue(frames.archived(b));
        assertFalse(frames.live(b));

        frames.clearSession("");
        frames.created("", 3, "top", "world-b");
        assertNull(frames.observedContext("", 3));
        assertTrue(frames.navigate("top", "", "t2", "https://other.test/", true));
        assertSame(b, frames.context("", 3));
        assertNull(frames.context("", 4));
        assertTrue(frames.belongs(b, 20));
        assertTrue(frames.archived(a));
        assertFalse(frames.live(a));
    }

    @Test public void bfcacheRestorePreservesDocumentAndLiveContextsUnlessDestroyed() {
        ScriptFrames frames = fixture();
        frames.created("", 2, "top", "u-script");
        ScriptFrames.Context scriptCtx = frames.context("", 2);
        assertTrue(frames.belongs(scriptCtx, 10));

        // Simulate Chrome BFCache navigation away (executionContextsCleared + frameNavigated).
        frames.clearSession("");
        assertFalse(frames.live(scriptCtx));
        assertTrue(frames.archived(scriptCtx));
        assertFalse(frames.navigate("top", "", "t2", "https://top.test/history", true));
        assertFalse(frames.live(scriptCtx));
        assertTrue(frames.archived(scriptCtx));

        // History back with original loaderId restores the exact document & context.
        assertTrue(frames.navigate("top", "", "t1", "https://top.test/", true));
        assertTrue(frames.live(scriptCtx));
        assertTrue(frames.belongs(scriptCtx, 10));

        // An explicitly destroyed context must never be restored from BFCache.
        frames.clearSession("");
        assertFalse(frames.navigate("top", "", "t3", "https://top.test/other", true));
        frames.destroyed("", 2, "u-script");
        assertFalse(frames.archived(scriptCtx));
        assertTrue(frames.navigate("top", "", "t1", "https://top.test/", true));
        assertFalse(frames.live(scriptCtx));
    }

    @Test public void earlyContextCreatedOnAttachedPlaceholderSurvivesFirstNavigate() {
        ScriptFrames frames = fixture();
        frames.attached("cross", "top");
        // Natively-inherited OOPIF emits executionContextCreated before first frameNavigated/getFrameTree.
        frames.created("s-cross", 2, "cross", "u-cross");
        ScriptFrames.Context cross = frames.context("s-cross", 2);
        assertTrue(frames.live(cross));
        assertEquals("", cross.document.url);

        frames.navigate("cross", "top", "c1", "https://cross.test/frame", false);
        assertTrue(frames.live(cross));
        assertEquals("https://cross.test/frame", cross.document.url);
        assertTrue(frames.belongs(cross, 10));

        // Subsequent real navigation must still revoke the old context.
        frames.navigate("cross", "top", "c2", "https://cross.test/next", false);
        assertFalse(frames.live(cross));
    }

    @Test public void parentSwapDetachDoesNotEvictNewOopifContexts() {
        ScriptFrames frames = fixture();
        frames.attached("", "cross", "top");
        frames.created("", 2, "cross", "u-local-blank");
        ScriptFrames.Context localBlank = frames.context("", 2);
        assertTrue(frames.live(localBlank));

        // New OOPIF session commits and announces before parent finishes emitting frameDetached(reason="swap").
        frames.created("s-cross", 2, "cross", "u-oopif");
        ScriptFrames.Context oopif = frames.context("s-cross", 2);
        assertTrue(frames.live(oopif));
        frames.navigate("s-cross", "cross", "top", "c1", "http://localhost:8080/frame?case=cross", false);
        frames.attached("s-cross", "nested", "cross");
        frames.created("s-nested", 2, "nested", "u-nested");
        ScriptFrames.Context nested = frames.context("s-nested", 2);
        assertTrue(frames.live(nested));

        // Parent's delayed swap detach must revoke only the parent's local blank context,
        // keeping the new OOPIF and its nested child live.
        frames.detached("", "cross", false);
        assertFalse(frames.live(localBlank));
        assertTrue(frames.live(oopif));
        assertTrue(frames.live(nested));

        // Later, if s-cross itself swaps out to a new origin, both s-cross and its old nested child are revoked.
        frames.detached("s-cross", "cross", false);
        assertFalse(frames.live(oopif));
        assertFalse(frames.live(nested));
    }

    @Test public void earlyContextBeforeFrameAttachedPromotesInPlaceWithAnchor() {
        ScriptFrames frames = fixture();
        frames.created("s-cross", 2, "cross", "u-cross");
        assertNull(frames.context("s-cross", 2));
        ScriptFrames.Context observed = frames.observedContext("s-cross", 2);
        assertNotNull(observed);
        assertTrue(frames.tracked(observed));
        assertFalse(frames.live(observed));

        // Early anchor timeOrigin written before Page.frameAttached must survive in-place promotion.
        observed.document.timeOrigin = 42.5;

        frames.attached("", "cross", "top");
        ScriptFrames.Context cross = frames.context("s-cross", 2);
        assertSame(observed, cross);
        assertTrue(frames.live(cross));
        assertEquals(Double.valueOf(42.5), cross.document.timeOrigin);

        frames.navigate("s-cross", "cross", "top", "c1", "http://localhost:8080/frame", false);
        assertSame(observed, frames.context("s-cross", 2));
        assertTrue(frames.live(cross));
        assertEquals("http://localhost:8080/frame", cross.document.url);
        assertEquals(Double.valueOf(42.5), cross.document.timeOrigin);
        assertTrue(frames.belongs(cross, 10));
    }

    @Test public void unlinkedNestedOopifSurvivesSiblingNavigateAndLinksWhenParentAttaches() {
        ScriptFrames frames = fixture();
        frames.navigate("s-nested", "nested", "cross", "n1", "http://127.0.0.1:8080/frame?case=nested", false);
        frames.created("s-nested", 2, "nested", "u-nested");
        ScriptFrames.Context nested = frames.context("s-nested", 2);
        assertFalse(frames.live(nested));
        assertTrue(frames.tracked(nested));

        // Sibling navigation must not evict an unlinked OOPIF still waiting for its parent.
        frames.navigate("", "same", "top", "s1", "http://127.0.0.1:8080/frame?case=same", false);
        assertSame(nested, frames.context("s-nested", 2));
        assertTrue(frames.tracked(nested));

        // Parent appears: nested becomes live immediately.
        frames.attached("", "cross", "top");
        assertTrue(frames.live(nested));
        assertTrue(frames.belongs(nested, 10));

        // Main-frame navigation must still evict unlinked orphans from the old page.
        frames.navigate("s-orphan", "orphan", "missing", "o1", "http://127.0.0.1:8080/orphan", false);
        frames.created("s-orphan", 3, "orphan", "u-orphan");
        ScriptFrames.Context orphan = frames.context("s-orphan", 3);
        assertTrue(frames.tracked(orphan));
        frames.navigate("", "top", "", "t2", "https://top.test/next", true);
        assertFalse(frames.tracked(orphan));
    }
}
