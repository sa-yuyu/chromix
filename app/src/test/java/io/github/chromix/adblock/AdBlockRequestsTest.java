package io.github.chromix.adblock;

import java.util.ArrayList;
import java.util.concurrent.FutureTask;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.github.chromix.adblock.AdBlockRequests.*;

public class AdBlockRequestsTest {
    private static final AdBlockBrowser.Connection BROWSER = new AdBlockFrameFetchTest.Socket();

    private static Pending request(String session, boolean browser) {
        var key = new RequestKey(session, "id", browser ? BROWSER : null);
        return new Pending(key, null, key.id(), "network", "", false, 0, null, "", "doc", "log");
    }

    @Test public void detachDuringRegistrationReleasesOnceAndCancelsBothTimers() {
        var requests = new AdBlockRequests();
        var item = request("child", true);
        assertTrue(requests.begin(item));
        assertFalse(requests.begin(request("child", true)));
        var match = new FutureTask<>(() -> true);
        requests.arm(item, match);
        assertTrue(requests.decide(item));
        assertTrue(match.isCancelled());
        assertFalse(requests.decide(item));
        var registration = new FutureTask<>(() -> true);
        requests.arm(item, registration);
        var released = new ArrayList<Pending>();
        requests.drain("child", released::add);
        requests.drain(null, released::add);
        assertTrue(registration.isCancelled());
        assertEquals(1, released.size());
        assertTrue(released.get(0).needsRelease());
        assertFalse(requests.send(item));
    }

    @Test public void lateReplyCannotRemoveReusedIdOrTriggerSecondSend() {
        var requests = new AdBlockRequests();
        var old = request("child", true);
        requests.begin(old);
        assertTrue(requests.decide(old));
        assertTrue(requests.send(old));
        assertFalse(requests.send(old));
        requests.drain("child", item -> assertFalse(item.needsRelease()));
        var next = request("child", true);
        assertTrue(requests.begin(next));
        assertFalse(requests.finish(old));
        assertTrue(requests.matching(next));
        assertTrue(requests.decide(next));
        assertTrue(requests.send(next));
        assertTrue(requests.finish(next));
        assertFalse(requests.finish(next));
    }

    @Test public void responseAndCapacityAreScopedToLiveSessions() {
        var requests = new AdBlockRequests();
        var first = request("one", false);
        var second = request("two", false);
        requests.begin(first);
        requests.begin(second);
        assertEquals(2, requests.inFlight());
        assertEquals(0, requests.sent());
        assertTrue(requests.full(MATCH_LIMIT - 2));
        assertFalse(requests.full(MATCH_LIMIT - 3));
        requests.remember(first, first.decision);
        requests.remember(second, second.decision);
        requests.drain("one", item -> assertFalse(item.needsRelease()));
        assertEquals(1, requests.inFlight());
        assertFalse(requests.full(MATCH_LIMIT - 2));
        assertNull(requests.response("one", "network"));
        assertTrue(requests.matching(second));
        assertSame(second.decision, requests.response("two", "network"));
        assertNull(requests.response("two", "network"));
    }

    @Test public void sentRequestsReleaseMatchingCapacityAndRespectSentLimit() {
        var requests = new AdBlockRequests();
        var item = request("one", false);
        assertTrue(requests.begin(item));
        assertTrue(requests.full(MATCH_LIMIT - 1));
        assertTrue(requests.decide(item));
        assertEquals(1, requests.inFlight());
        assertTrue(requests.send(item));
        assertEquals(0, requests.inFlight());
        assertEquals(1, requests.sent());
        assertFalse(requests.full(MATCH_LIMIT - 1));
        assertTrue(requests.finish(item));
        assertEquals(0, requests.sent());

        for (int i = 0; i < SENT_LIMIT; i++) {
            var key = new RequestKey("s", "r" + i, null);
            var sentItem = new Pending(key, null, key.id(), "n" + i, "", false, 0, null, "", "doc", "log");
            assertTrue(requests.begin(sentItem));
            assertTrue(requests.decide(sentItem));
            assertTrue(requests.send(sentItem));
        }
        assertEquals(0, requests.inFlight());
        assertEquals(SENT_LIMIT, requests.sent());
        assertTrue(requests.full(0));
        requests.drain("s", ignored -> {});
        assertEquals(0, requests.inFlight());
        assertEquals(0, requests.sent());
        assertFalse(requests.full(0));
    }
}
