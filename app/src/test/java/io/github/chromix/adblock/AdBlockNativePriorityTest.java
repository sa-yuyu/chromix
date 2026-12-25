// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockNativePriorityTest {
    @Test public void networkDecisionsPreemptQueuedCosmeticWorkAndPreserveFifoWithinPriority() throws Exception {
        var executor = new AdBlockNative.PriorityExecutor("Test-adblock-priority");
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean cancelledRan = new AtomicBoolean();
        AtomicInteger destroyed = new AtomicInteger();
        try {
            var blocker = executor.submit(AdBlockNative.PRIORITY_CONTROL, () -> {
                started.countDown();
                assertTrue(release.await(3, TimeUnit.SECONDS));
                order.add("blocker");
                return null;
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));

            var cosmetic1 = executor.submit(AdBlockNative.PRIORITY_COSMETIC, () -> { order.add("cosmetic-1"); return "c1"; });
            var cosmeticCancelled = executor.submit(AdBlockNative.PRIORITY_COSMETIC, () -> {
                cancelledRan.set(true);
                order.add("cosmetic-cancelled");
                return "cc";
            });
            var cosmetic2 = executor.submit(AdBlockNative.PRIORITY_COSMETIC, () -> { order.add("cosmetic-2"); return "c2"; });
            var scripts = executor.submit(AdBlockNative.PRIORITY_SCRIPTS, () -> { order.add("scripts"); return "s"; });
            var decision1 = executor.submit(AdBlockNative.PRIORITY_DECISION, () -> { order.add("decision-1"); return "d1"; });
            var decision2 = executor.submit(AdBlockNative.PRIORITY_DECISION, () -> { order.add("decision-2"); return "d2"; });

            assertTrue(cosmeticCancelled.cancel(false));
            release.countDown();

            blocker.get(3, TimeUnit.SECONDS);
            assertEquals("d1", decision1.get(3, TimeUnit.SECONDS));
            assertEquals("d2", decision2.get(3, TimeUnit.SECONDS));
            assertEquals("s", scripts.get(3, TimeUnit.SECONDS));
            assertEquals("c1", cosmetic1.get(3, TimeUnit.SECONDS));
            assertEquals("c2", cosmetic2.get(3, TimeUnit.SECONDS));
            assertFalse(cancelledRan.get());
            assertEquals(List.of("blocker", "decision-1", "decision-2", "scripts", "cosmetic-1", "cosmetic-2"), order);
        } finally {
            executor.close(destroyed::incrementAndGet);
            executor.stopped().get(3, TimeUnit.SECONDS);
        }
        assertEquals(1, destroyed.get());
        assertTrue(executor.submit(AdBlockNative.PRIORITY_DECISION, () -> "after-close").isCancelled());
    }
}
