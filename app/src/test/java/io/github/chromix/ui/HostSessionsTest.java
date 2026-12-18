package io.github.chromix.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public final class HostSessionsTest {
    @Test public void recreatedHostConsumesOnlyItsOwnResultOnce() {
        var sessions = new HostSessions<Object, String>();
        Object host = new Object(), recreated = new Object(), other = new Object();
        sessions.start(host, "a", "first");
        sessions.start(other, "b", "second");
        String saved = sessions.token(host);
        assertNull(sessions.detach(host, false));
        sessions.attach(recreated, saved);
        assertNull(sessions.take(host, saved));
        assertNull(sessions.take(recreated, "b"));
        assertEquals("first", sessions.take(recreated, saved));
        assertNull(sessions.take(recreated, saved));
        assertEquals("second", sessions.take(other, "b"));
    }

    @Test public void replacementHostCanAttachBeforeOldHostIsDestroyed() {
        var sessions = new HostSessions<Object, String>();
        Object old = new Object(), next = new Object();
        sessions.start(old, "draft", "content");
        sessions.attach(next, sessions.token(old));
        assertNull(sessions.get(old));
        assertSame(next, sessions.owner("draft"));
        assertEquals("content", sessions.get(next));
        assertNull(sessions.detach(old, true));
        assertEquals("content", sessions.take(next, "draft"));
        assertNull(sessions.owner("draft"));
    }

    @Test public void finishingOrClosingReleasesDraftWithoutReplacingPendingRequest() {
        var sessions = new HostSessions<Object, String>();
        Object host = new Object();
        sessions.start(host, "a", "first");
        assertThrows(IllegalStateException.class, () -> sessions.start(host, "b", "second"));
        assertEquals("first", sessions.detach(host, true));
        sessions.attach(host, "a");
        assertNull(sessions.token(host));
        sessions.start(host, "b", "second");
        var released = new java.util.ArrayList<String>();
        sessions.close(released::add);
        assertEquals(java.util.List.of("second"), released);
        assertNull(sessions.token(host));
    }
}
