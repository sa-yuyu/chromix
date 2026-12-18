package io.github.chromix.adblock;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.github.chromix.adblock.AdBlockPreparation.Kind.*;

public final class AdBlockPublicationTest {
    @Test public void shutdownOwnsQueuedCandidateEvenIfCallbackArrivesLater() {
        var queue = new ArrayDeque<Runnable>();
        var released = new ArrayList<String>();
        var published = new ArrayList<String>();
        var publication = new AdBlockPublication<String>(released::add);
        publication.submit("pending", queue::add, published::add);
        publication.discardPending();
        publication.discardPending();
        queue.remove().run();
        assertTrue(published.isEmpty());
        assertEquals(List.of("pending"), released);
    }

    @Test public void rejectedDispatchReleasesOnlyUnpublishedCandidate() {
        var queue = new ArrayDeque<Runnable>();
        var released = new ArrayList<String>();
        var published = new ArrayList<String>();
        var publication = new AdBlockPublication<String>(released::add);
        publication.submit("active", queue::add, published::add);
        queue.remove().run();
        publication.submit("rejected", task -> false, published::add);
        publication.discardPending();
        assertEquals(List.of("active"), published);
        assertEquals(List.of("rejected"), released);
    }

    @Test public void staleResultsCannotOverrideNewerEditsAndReuseRequiresLiveEngine() {
        for (var kind : values()) assertFalse(AdBlockPublication.accepts(4, 5, kind, true));
        assertFalse(AdBlockPublication.accepts(5, 5, CONFIGURE, false));
        assertFalse(AdBlockPublication.accepts(5, 5, UNCHANGED, false));
        assertTrue(AdBlockPublication.accepts(5, 5, CONFIGURE, true));
        assertTrue(AdBlockPublication.accepts(5, 5, REPLACE, false));
        assertTrue(AdBlockPublication.accepts(5, 5, CACHE_ONLY, false));
    }
}
