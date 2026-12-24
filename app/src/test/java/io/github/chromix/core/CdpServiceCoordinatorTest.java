// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class CdpServiceCoordinatorTest {
    @Test public void staleFailureCannotEraseNewServiceAndFreshFailureRearms() {
        var gate = new CdpServiceCoordinator.Gate();
        long old = gate.generation();
        gate.signal();
        gate.failed(old);
        Runnable retry = () -> fail();
        assertFalse(gate.register(retry, retry));
        gate.failed(gate.generation());
        assertTrue(gate.register(retry, retry));
        assertTrue(gate.expire(retry));
        gate.signal();
    }

    @Test public void timeoutAndNotificationHaveOneWinnerPerTab() {
        var gate = new CdpServiceCoordinator.Gate();
        var count = new AtomicInteger();
        Runnable first = count::incrementAndGet;
        Runnable second = () -> fail();
        assertTrue(gate.register(first, first));
        assertTrue(gate.register(second, second));
        assertTrue(gate.expire(second));
        gate.signal();
        assertFalse(gate.expire(first));
        gate.signal();
        assertEquals(1, count.get());
    }

    @Test(timeout=2000) public void signalWakesAlreadyWaitingAndLateWorkers() throws Exception {
        var gate = new CdpServiceCoordinator.Gate();
        var worker = new Thread(() -> {
            try { gate.await(10000); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        worker.setDaemon(true);
        worker.start();
        try {
            while (worker.getState() != Thread.State.TIMED_WAITING) Thread.sleep(1);
            gate.signal();
            worker.join(500);
            assertFalse(worker.isAlive());
            gate.await(10000);
        } finally { worker.interrupt(); }
    }
}
