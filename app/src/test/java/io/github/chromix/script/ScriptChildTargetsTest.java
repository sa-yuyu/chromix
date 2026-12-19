// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.script.ScriptEarlyRuntime.Target;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptChildTargetsTest {
    private final Target root = new Target("", "");
    private final Target outer = new Target("outer", "");
    private final Target inner = new Target("inner", "outer");
    private final Map<String, Target> targets = new HashMap<>();

    public ScriptChildTargetsTest() {
        root.initialized = true;
        for (Target t : List.of(root, outer, inner)) targets.put(t.session, t);
    }

    @Test public void nestedBridgeSurvivesChildWinningTheRegistrationLock() {
        verifyBridge(List.of(inner));
    }

    @Test public void nestedBridgeSurvivesUnorderedRefresh() {
        verifyBridge(List.of(inner, outer, root));
    }

    private void verifyBridge(List<Target> first) {
        ScriptFrames frames = new ScriptFrames();
        frames.navigate("", "top", "", "t1", "https://a.test/", true);
        frames.assignTopTimeOrigin(10);
        // The root saw a local initial document before Chrome swapped in the outer OOPIF.
        frames.seedChild("", "cross", "top", "initial", "");
        frames.detached("", "cross", false);
        outer.childDiscovery = new CompletableFuture<>();
        List<ScriptFrames.Context> bridges = new ArrayList<>();
        Consumer<Target> initialize = target -> {
            if (target == outer) {
                frames.navigate("outer", "cross", "top", "c1", "https://b.test/", false);
            } else {
                assertSame(inner, target);
                frames.navigate("inner", "nested", "cross", "n1", "https://a.test/nested", false);
                frames.created("inner", 13, "nested");
                bridges.add(frames.context("inner", 13));
            }
            target.initialized = true;
        };
        ScriptChildTargets.initializePending(targets, first, initialize);
        ScriptChildTargets.initializePending(targets, List.of(outer), initialize);
        assertEquals(1, bridges.size());
        var bridge = bridges.get(0);
        assertTrue(frames.belongs(bridge, 10));
        assertSame(bridge, frames.context("inner", 13));
        assertFalse(outer.childDiscovery.isDone());
        frames.navigate("outer", "cross", "top", "c2", "https://b.test/next", false);
        assertFalse(frames.live(bridge));
    }

    @Test public void failedParentBlocksDescendantsUntilRepairButNotSiblings() {
        Target sibling = new Target("sibling", "");
        targets.put(sibling.session, sibling);
        List<String> attempts = new ArrayList<>();
        ScriptChildTargets.initializePending(targets, List.of(inner, outer, sibling), target -> {
            attempts.add(target.session);
            target.initialized = target != outer;
        });
        assertEquals(List.of("outer", "sibling"), attempts);
        ScriptChildTargets.initializePending(targets, List.of(inner), target -> {
            attempts.add(target.session);
            target.initialized = true;
        });
        assertEquals(List.of("outer", "sibling", "outer", "inner"), attempts);
    }

    @Test public void detachmentAndReplacementInvalidatePendingWork() {
        ScriptChildTargets.initializePending(targets, List.of(inner), target -> {
            assertSame(outer, target);
            targets.remove("outer");
            target.initialized = true;
        });
        ScriptChildTargets.initializePending(targets, List.of(inner), target -> fail("detached parent"));
        targets.put("outer", outer);
        targets.put("inner", new Target("inner", "outer"));
        ScriptChildTargets.initializePending(targets, List.of(inner), target -> fail("superseded session"));
    }
}
