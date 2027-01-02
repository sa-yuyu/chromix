// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.adblock.AdBlockRequests.Pending;
import io.github.chromix.adblock.AdBlockRequests.RequestKey;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ModuleLog.RequestStatus;
import io.github.chromix.core.RecordingCdp;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockRequestDeliveryTest {
    private record Command(String method, String id, int timeout, Thread thread, CompletableFuture<JSONObject> reply) {}
    private final List<Command> commands = new ArrayList<>();
    private final AdBlockBrowser.Connection browser = new AdBlockFrameFetchTest.Socket() {
        @Override public CompletableFuture<JSONObject> send(String method, JSONObject params, int timeout) {
            var reply = new CompletableFuture<JSONObject>();
            commands.add(new Command(method, params.optString("requestId"), timeout, Thread.currentThread(), reply));
            return reply;
        }
    };
    private final AdBlockCounts counts = new AdBlockCounts(new AdBlockCounts.Store() {
        @Override public long add(long delta) { return delta; }
        @Override public void close() {}
    }, error -> fail());
    private final AdBlockSession owner = new AdBlockSession(1, () -> null, JSONObject::new,
            new ModuleLog(), counts.new Tab(false), new AdBlockPageLog(), null);
    private final AdBlockRequests requests = new AdBlockRequests();
    private final ManualResourceTimers timers = new ManualResourceTimers(400);
    private final AdBlockRequestDelivery delivery = new AdBlockRequestDelivery(owner, requests, timers);
    private AdBlockDecision block;
    private JSONObject details;
    private Thread loopThread;

    @Before public void setUp() throws Exception {
        block = AdBlockDecision.from(new JSONObject().put("action", "block"));
        details = new JSONObject().put("url", "https://test.example/ad").put("type", "sub_frame");
        owner.log.recording(true);
        owner.pageLog.navigate("doc", "https://test.example/");
        loopThread = owner.loop.submit(Thread::currentThread).get(2, TimeUnit.SECONDS);
    }

    @After public void close() {
        timers.close();
        owner.close();
        owner.awaitClosed();
        counts.close();
    }

    private interface Step { void run() throws Exception; }

    private void onLoop(Step step) throws Exception {
        owner.loop.submit(() -> { step.run(); return null; }).get(2, TimeUnit.SECONDS);
    }

    private Pending decide(AdBlockBrowser.Connection connection, AdBlockDecision decision) {
        var key = new RequestKey("child", "id", connection);
        long logId = owner.log.begin(1, details.optString("url"), "", "", "sub_frame");
        var item = new Pending(key, owner.rootFrames, key.id(), "network", "frame", true,
                logId, details, "", "doc", "doc");
        assertTrue(requests.begin(item));
        assertTrue(requests.decide(item));
        item.decision = decision;
        return item;
    }

    private void sendBlock(AdBlockBrowser.Connection connection) throws Exception {
        Pending item = decide(connection, block);
        delivery.send(item, AdBlockRequestAction.create(item.id, details, block, ""), false);
    }

    private final class Registration {
        final CompletableFuture<Void> done = new CompletableFuture<>();
        Runnable written;

        void start() throws Exception {
            Pending item = decide(browser, AdBlockDecision.ALLOW_NO_MATCH);
            delivery.afterScripts(item, AdBlockRequestAction.create(item.id, details, item.decision, ""), false,
                    callback -> { written = callback; return done; });
            assertEquals(1, requests.inFlight());
            assertEquals(0, requests.sent());
        }
    }

    private void assertTotals(long confirmed, long blocked) {
        assertEquals(confirmed, owner.confirmedRequests);
        assertEquals(blocked, owner.counts.blocked());
        assertEquals(blocked, owner.pageLog.total());
    }

    private void assertStatus(RequestStatus status, int count) {
        var entries = owner.log.query(ModuleLog.Source.ADBLOCK, null, ModuleLog.Kind.REQUEST, "", 0, 20);
        assertEquals(count, entries.stream().filter(entry -> entry.requestStatus() == status).count());
    }

    @Test public void writeCompletionFailureAndTimeoutCanEachWinOnlyOnce() throws Exception {
        for (int i = 0; i < 4; i++) {
            var registration = new Registration();
            onLoop(registration::start);
            Runnable timeout = timers.callbacks.get(i);
            switch (i) {
                case 0 -> registration.written.run();
                case 1 -> registration.done.complete(null);
                case 2 -> registration.done.completeExceptionally(new IOException());
                case 3 -> onLoop(timeout::run);
            }
            onLoop(() -> {
                assertEquals(0, requests.inFlight());
                assertEquals(1, requests.sent());
            });
            assertTrue(timers.timers.get(i).isCancelled());
            assertEquals(i + 1, commands.size());
            Command command = commands.get(i);
            assertSame(loopThread, command.thread());
            assertEquals("Fetch.continueRequest", command.method());
            assertEquals("id", command.id());
            assertEquals(3000, command.timeout());
            assertTotals(i, 0);
            onLoop(() -> {
                registration.written.run();
                registration.done.complete(null);
                timeout.run();
                command.reply().complete(new JSONObject());
                assertEquals(1, requests.sent()); // Even inline completion must dispatch the acknowledgement.
            });
            onLoop(() -> assertEquals(0, requests.sent()));
            assertEquals(i + 1, commands.size());
            assertTotals(i + 1, 0);
            assertStatus(RequestStatus.ALLOWED, i + 1);
        }
    }

    @Test public void detachReleasesOnceAndQueuedSendCannotClaimReusedId() throws Exception {
        var old = new Registration();
        var next = new Registration();
        onLoop(() -> {
            old.start();
            old.written.run();
            delivery.forget("child");
            delivery.forget("child");
            next.start();
        });
        old.done.complete(null);
        timers.callbacks.get(0).run();
        onLoop(() -> {
            assertEquals(1, requests.inFlight());
            assertEquals(0, requests.sent());
            assertTrue(timers.timers.get(0).isCancelled());
            assertFalse(timers.timers.get(1).isCancelled());
            assertEquals(1, commands.size());
            assertEquals("Fetch.continueRequest", commands.get(0).method());
            assertEquals(1500, commands.get(0).timeout());
            assertStatus(RequestStatus.UNKNOWN, 1);
            next.done.complete(null);
        });
        onLoop(() -> {
            assertEquals(2, commands.size());
            commands.get(1).reply().complete(new JSONObject());
        });
        onLoop(() -> assertTotals(1, 0));
    }

    @Test public void oldSuccessAndFailureCannotCountOrReleaseNewBlock() throws Exception {
        onLoop(() -> {
            sendBlock(browser);
            delivery.forget("child");
            sendBlock(browser);
            delivery.forget("child");
            sendBlock(browser);
        });
        commands.get(0).reply().complete(new JSONObject());
        commands.get(1).reply().completeExceptionally(new IOException());
        onLoop(() -> {
            assertEquals(3, commands.size());
            assertEquals(1, requests.sent());
            assertTotals(0, 0);
            assertStatus(RequestStatus.UNKNOWN, 2);
            assertStatus(RequestStatus.PENDING, 1);
            assertEquals("Fetch.failRequest", commands.get(2).method());
            commands.get(2).reply().complete(new JSONObject());
        });
        onLoop(() -> {
            assertEquals(0, requests.sent());
            assertTotals(1, 1);
            assertStatus(RequestStatus.BLOCKED, 1);
        });
    }

    @Test public void onlyLiveBrowserFailureRetriesAsAllow() throws Exception {
        onLoop(() -> sendBlock(browser));
        commands.get(0).reply().completeExceptionally(new CdpErrors.SessionDetachedException());
        onLoop(() -> {
            assertEquals(1, commands.size());
            sendBlock(browser);
        });
        commands.get(1).reply().completeExceptionally(new IOException());
        onLoop(() -> {
            assertEquals(3, commands.size());
            assertEquals("Fetch.continueRequest", commands.get(2).method());
            assertEquals(1500, commands.get(2).timeout());
            assertEquals(0, requests.sent());
            assertTotals(0, 0);
            assertStatus(RequestStatus.FAILED, 2);
            assertNull(owner.failure);
        });
    }

    @Test public void pageFailureRetiresSessionWithoutRetryingOnBrowser() throws Exception {
        owner.cdp = new RecordingCdp().client;
        owner.cdp.close();
        onLoop(() -> sendBlock(null));
        assertTrue(owner.awaitClosed(TimeUnit.SECONDS.toNanos(2)));
        assertTrue(owner.failure.contains("Fetch.failRequest"));
        assertTrue(commands.isEmpty());
        assertEquals(0, requests.sent());
        assertTotals(0, 0);
        assertStatus(RequestStatus.FAILED, 1);
    }

    @Test public void detachedPageCommandUsesChildSessionAndDoesNotReleaseBrowser() throws Exception {
        var wire = new RecordingCdp();
        owner.cdp = wire.client;
        onLoop(() -> {
            sendBlock(null);
            wire.client.sessionsDetached(Set.of("child"));
        });
        onLoop(() -> {
            assertEquals(0, requests.sent());
            assertTrue(commands.isEmpty());
            assertTotals(0, 0);
            assertStatus(RequestStatus.FAILED, 1);
            assertNull(owner.failure);
        });
    }
}
