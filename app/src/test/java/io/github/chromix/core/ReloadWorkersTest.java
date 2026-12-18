package io.github.chromix.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.*;

public class ReloadWorkersTest {
    @Test public void blockedWriterIsIsolatedAndQueuedWritesStayOrdered() throws Exception {
        ExecutorService slow = ReloadWorkers.connectionWriter();
        ExecutorService other = ReloadWorkers.connectionWriter();
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        List<Integer> order = new ArrayList<>();
        try {
            slow.submit(() -> { started.countDown(); release.await(); order.add(1); return null; });
            assertTrue(started.await(2, SECONDS));
            Future<?> queued = slow.submit(() -> order.add(2));
            other.submit(() -> {}).get(2, SECONDS);
            assertFalse(queued.isDone());
            release.countDown();
            queued.get(2, SECONDS);
            assertEquals(List.of(1, 2), order);
            slow.shutdown();
            assertTrue(slow.awaitTermination(2, SECONDS));
            other.submit(() -> {}).get(2, SECONDS);
        } finally {
            release.countDown();
            slow.shutdownNow();
            other.shutdownNow();
        }
    }

    @Test public void idleWriterRestartsUntilConnectionCloses() throws Exception {
        ThreadPoolExecutor writer = (ThreadPoolExecutor) ReloadWorkers.connectionWriter();
        try {
            writer.setKeepAliveTime(20, TimeUnit.MILLISECONDS);
            Thread first = writer.submit(Thread::currentThread).get(2, SECONDS);
            first.join(2000);
            assertFalse(first.isAlive());
            assertNotSame(first, writer.submit(Thread::currentThread).get(2, SECONDS));
            writer.shutdownNow();
            assertTrue(writer.awaitTermination(2, SECONDS));
            assertThrows(RejectedExecutionException.class, () -> writer.execute(() -> {}));
        } finally {
            writer.shutdownNow();
        }
    }
}
