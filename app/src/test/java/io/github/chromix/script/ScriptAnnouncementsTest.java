package io.github.chromix.script;

import io.github.chromix.script.ScriptEarlyRuntime.Prepared;
import io.github.chromix.script.ScriptAnnouncements.Pending;
import org.junit.Test;
import static org.junit.Assert.*;

public class ScriptAnnouncementsTest {
    private final ScriptFrames frames = new ScriptFrames();
    private final ScriptAnnouncements events = new ScriptAnnouncements(frames);
    private final Prepared item = new Prepared(new ScriptStore.Entry("one",
            "// ==UserScript==\n// @name test\n// @match https://example.test/*\n// ==/UserScript==\nvoid 0;", true));

    private Pending waiting() {
        frames.navigate("root", "", "", "about:blank", true);
        frames.created("", 1, "root");
        return new Pending(item, "object", "https://example.test/", frames.context("", 1), 1d, false);
    }

    @Test public void valuesRefreshAllowsOldIdentityUntilContentIsRemoved() {
        events.install(item);
        events.retire(item);
        events.remove(item);
        assertTrue(events.find(item.fallbackAnnounce).fallback());
        assertSame(item, events.find(item.announce).item());
        var dynamic = new Prepared(item.entry);
        events.onDemand(dynamic);
        assertSame(dynamic, events.find(dynamic.announce).item());
        var fallbackMatch = events.find(dynamic.fallbackAnnounce);
        assertNotNull(fallbackMatch);
        assertTrue(fallbackMatch.fallback());
        assertSame(dynamic, fallbackMatch.item());
        events.purge(item.entry.id);
        assertNull(events.find(dynamic.announce));
        assertNull(events.find(dynamic.fallbackAnnounce));
        assertNull(events.find(item.fallbackAnnounce));
        assertNull(events.find(item.announce));
    }

    @Test public void replacingOrRollingBackALaunchKeepsTheSharedBaseUntilLastRemoval() {
        item.baseSource = "base";
        item.source = "old";
        var next = new Prepared(item.entry, item.realm, item);
        next.baseSource = item.baseSource;
        next.source = "new";
        events.install(item);
        events.install(next);
        assertTrue(events.sharedBase(item));
        assertTrue(events.sharedBase(next));
        assertSame(item, events.find(item.announce).item());
        assertSame(next, events.find(next.fallbackAnnounce).item());
        events.remove(next);
        assertTrue(events.owns(item.key));
        assertFalse(events.owns(next.announce));
        assertFalse(events.sharedBase(item));
        events.install(next);
        events.retire(item);
        events.remove(item);
        assertTrue(events.owns(next.key));
        assertFalse(events.owns(item.announce));
        assertSame(item, events.find(item.fallbackAnnounce).item());
        events.remove(next);
        assertFalse(events.owns(item.key));
    }

    @Test public void queuedAnnouncementDeliveredOnceWhenDocumentBecomesKnown() {
        Pending event = waiting();
        assertTrue(events.defer(event));
        assertTrue(events.ready().isEmpty());
        event.context().document.url = event.url();
        assertEquals(java.util.List.of(event), events.ready());
        assertTrue(events.ready().isEmpty());
        assertFalse(events.defer(event));
    }

    @Test public void reusedContextIdCannotReceiveAnnouncementFromPreviousDocument() {
        Pending event = waiting();
        assertTrue(events.defer(event));
        frames.clearSession("");
        frames.navigate("root", "", "next", event.url(), true);
        frames.created("", 1, "root");
        assertNotSame(event.context(), frames.context("", 1));
        assertTrue(events.ready().isEmpty());
    }

    @Test public void disconnectDropsDeferredAndActiveRegistrations() {
        var event = waiting();
        events.install(item);
        assertTrue(events.defer(event));
        events.clear();
        event.context().document.url = event.url();
        assertTrue(events.ready().isEmpty());
        assertNull(events.find(item.announce));
    }
}
