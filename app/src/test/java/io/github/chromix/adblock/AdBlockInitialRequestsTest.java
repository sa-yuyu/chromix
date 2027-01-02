// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.adblock.AdBlockRequests.RequestKey;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockInitialRequestsTest {
    private final List<String> actions = new ArrayList<>();
    private final AdBlockBrowser.Connection socket = new AdBlockFrameFetchTest.Socket() {
        @Override public void allow(String id) { actions.add("allow " + id); }
    };
    private final AdBlockFrames frames = new AdBlockFrames();
    private final RequestKey key = new RequestKey("s", "r", socket);
    private final ManualResourceTimers loop = new ManualResourceTimers();
    private final AdBlockInitialRequests initial = new AdBlockInitialRequests(loop);

    @After public void stop() { loop.close(); }

    @Test public void lateTimeoutCannotReleaseReplacementEvenWithIdenticalInputs() {
        Runnable resume = () -> actions.add("match");
        initial.await(key, frames, resume);
        initial.await(key, frames, resume);
        assertEquals(1, loop.timers.size());
        loop.callbacks.get(0).run();
        assertEquals(0, initial.size());
        initial.await(key, frames, resume);
        loop.callbacks.get(0).run();
        assertEquals(1, initial.size());
        assertTrue(initial.contains(key));
        assertFalse(loop.timers.get(1).isCancelled());
        assertEquals(List.of("allow r"), actions);
        initial.treeReady(frames);
        assertTrue(loop.timers.get(1).isCancelled());
        loop.callbacks.get(1).run();
        initial.detached(frames);
        initial.close();
        assertEquals(List.of("allow r", "match"), actions);
        assertEquals(0, initial.size());
    }

    @Test public void detachAndCloseOnlyReleaseTheirOwnOutstandingPausesOnce() {
        var other = new AdBlockFrames();
        initial.await(key, frames, () -> fail("detached"));
        initial.await(new RequestKey("other", "b", socket), other, () -> fail("closed"));
        initial.detached(frames);
        assertTrue(loop.timers.get(0).isCancelled());
        assertFalse(loop.timers.get(1).isCancelled());
        assertEquals(1, initial.size());
        initial.await(key, other, () -> fail("replacement"));
        loop.callbacks.get(0).run();
        initial.treeReady(frames);
        initial.detached(frames);
        assertEquals(List.of("allow r"), actions);
        assertEquals(2, initial.size());
        initial.close();
        initial.close();
        initial.detached(other);
        initial.treeReady(other);
        loop.callbacks.forEach(Runnable::run);
        assertTrue(loop.timers.stream().allMatch(Future::isCancelled));
        assertEquals(List.of("allow b", "allow r", "allow r"), actions.stream().sorted().toList());
        assertEquals(0, initial.size());
    }

    @Test public void rejectedTimerLeavesReleaseToCaller() {
        loop.shutdown();
        assertThrows(RejectedExecutionException.class, () -> initial.await(key, frames, () -> fail()));
        initial.close();
        assertEquals(0, initial.size());
        assertTrue(actions.isEmpty());
    }
}
