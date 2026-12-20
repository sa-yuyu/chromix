// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockSessionRaceTest {
    @Test public void dispatchFutureFailsImmediatelyWhenLoopIsShutDownOrSessionClosed() throws Exception {
        AdBlockSession session = new AdBlockSession(1, () -> null, () -> null, null, null, null, null);
        try {
            CompletableFuture<Void> closedFuture = new CompletableFuture<>();
            session.closed = true;
            session.dispatchFuture(closedFuture, () -> fail("must not run when closed"));
            assertThrows(CancellationException.class,
                    () -> closedFuture.get(500, TimeUnit.MILLISECONDS));

            session.closed = false;
            session.loop.shutdownNow();
            CompletableFuture<Void> rejectedFuture = new CompletableFuture<>();
            session.dispatchFuture(rejectedFuture, () -> fail("must not run when rejected"));
            assertTrue(rejectedFuture.isCompletedExceptionally());
            assertThrows(CancellationException.class,
                    () -> rejectedFuture.get(100, TimeUnit.MILLISECONDS));
        } finally {
            session.loop.shutdownNow();
        }
    }
}
