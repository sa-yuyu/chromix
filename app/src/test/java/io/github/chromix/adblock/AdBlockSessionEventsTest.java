// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.RecordingCdp;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import static io.github.chromix.adblock.AdBlockSessionEvents.Result.*;
import static org.junit.Assert.*;

public final class AdBlockSessionEventsTest {
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    private final List<String> delivered = new ArrayList<>();
    private boolean closed, reject;
    private final AdBlockSessionEvents events = new AdBlockSessionEvents(task -> {
        if (reject) throw new RejectedExecutionException();
        tasks.add(task);
    }, () -> closed, message -> delivered.add(message.optString("method")));

    private static JSONObject message(String method) {
        try {
            return new JSONObject().put("method", method);
        } catch (JSONException failure) {
            throw new AssertionError(failure);
        }
    }

    private void drain() {
        while (!tasks.isEmpty()) tasks.remove().run();
    }

    @Test public void previewReceivesOnlySharedMethodsAndKeepsOrder() {
        var shared = List.of("Page.frameNavigated", "Page.frameStartedLoading", "Page.navigatedWithinDocument",
                "Fetch.requestPaused", "Network.requestWillBeSent", "Network.loadingFinished", "Network.loadingFailed");
        var pageOnly = List.of("Runtime.bindingCalled", "Runtime.executionContextCreated",
                "Runtime.executionContextDestroyed", "Runtime.executionContextsCleared",
                "Target.attachedToTarget", "Target.detachedFromTarget", "Inspector.detached");
        for (boolean preview : new boolean[]{true, false}) {
            for (String method : shared) assertEquals(QUEUED, events.offer(message(method), preview));
            for (String method : pageOnly) assertEquals(preview ? IGNORED : QUEUED, events.offer(message(method), preview));
            assertEquals(IGNORED, events.offer(message("Network.responseReceived"), preview));
            assertEquals(IGNORED, events.offer(new JSONObject(), preview));
            assertTrue(delivered.isEmpty());
            drain();
            var expected = new ArrayList<>(shared);
            if (!preview) expected.addAll(pageOnly);
            assertEquals(expected, delivered);
            delivered.clear();
        }
    }

    @Test public void browserAndPageShareWaitingSlotsAndReleaseBeforeDelivery() {
        assertEquals(QUEUED, events.offer(() -> assertEquals(QUEUED, events.offer(message("Page.frameAttached"), false))));
        for (int i = 1; i < 2048; i++) assertEquals(QUEUED, events.offer(message("Fetch.requestPaused"), false));
        assertEquals(FULL, events.offer(() -> fail("overflow browser task executed")));
        assertEquals(FULL, events.offer(message("Page.frameNavigated"), false));
        assertEquals(IGNORED, events.offer(message("Network.responseReceived"), false));
        assertEquals(2048, tasks.size());
        tasks.remove().run();
        assertEquals(2048, tasks.size());
        drain();
        assertEquals(2048, delivered.size());
        assertEquals("Page.frameAttached", delivered.get(2047));
    }

    @Test public void previewOverflowAndRejectedSubmissionsLeaveAllSlotsReusable() {
        var event = message("Network.loadingFailed");
        reject = true;
        assertEquals(REJECTED, events.offer(event, true));
        assertEquals(REJECTED, events.offer(event, false));
        assertEquals(REJECTED, events.offer(() -> fail("rejected task executed")));
        assertTrue(tasks.isEmpty());
        reject = false;
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 2048; i++) assertEquals(QUEUED, events.offer(event, true));
            assertEquals(FULL, events.offer(event, true));
            drain();
        }
        assertEquals(4096, delivered.size());
    }

    @Test public void aFullPageDoesNotBlockItsPreview() {
        var event = message("Network.requestWillBeSent");
        for (int i = 0; i < 2048; i++) assertEquals(QUEUED, events.offer(event, false));
        assertEquals(FULL, events.offer(event, false));
        var preview = new AdBlockSessionEvents(tasks::add, () -> false, ignored -> delivered.add("preview"));
        assertEquals(QUEUED, preview.offer(event, true));
        closed = true;
        drain();
        assertEquals(List.of("preview"), delivered);
    }

    @Test public void closureIsCheckedAtDeliveryAndStillAllowsTargetCleanup() {
        assertEquals(QUEUED, events.offer(message("Fetch.requestPaused"), true));
        assertEquals(QUEUED, events.offer(message("Page.frameNavigated"), false));
        assertEquals(QUEUED, events.offer(message("Runtime.bindingCalled"), false));
        assertEquals(QUEUED, events.offer(message("Target.attachedToTarget"), false));
        closed = true;
        assertEquals(QUEUED, events.offer(message("Target.detachedFromTarget"), false));
        assertEquals(QUEUED, events.offer(message("Inspector.detached"), false));
        assertEquals(IGNORED, events.offer(message("Inspector.detached"), true));
        assertEquals(QUEUED, events.offer(message("Network.loadingFinished"), false));
        drain();
        assertEquals(List.of("Target.attachedToTarget", "Target.detachedFromTarget", "Inspector.detached"), delivered);
    }

    @Test public void browserRequestsAreReleasedOnceOnClosureAndLoopRejection() throws Exception {
        var owner = new AdBlockSession(1, () -> null, () -> null, null, null, null, null);
        var wire = new RecordingCdp();
        var allowed = new ArrayList<String>();
        var bridge = new AdBlockFrameFetchTest.Socket() {
            @Override public void allow(String id) { allowed.add(id); }
        };
        try {
            var frame = owner.new FrameTarget(wire.client, owner.rootFrames, null);
            owner.closed = true;
            frame.browserRequest(bridge, new JSONObject().put("requestId", "closed"));
            owner.loop.shutdown();
            assertTrue(owner.awaitClosed(TimeUnit.SECONDS.toNanos(2)));
            frame.browserRequest(bridge, new JSONObject().put("requestId", "rejected"));
            assertEquals(List.of("closed", "rejected"), allowed);
            assertEquals(0, owner.observedRequests);
        } finally {
            owner.loop.shutdownNow();
            wire.client.close();
        }
    }
}
