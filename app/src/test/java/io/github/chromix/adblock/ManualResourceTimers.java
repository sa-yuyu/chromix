// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.assertEquals;

/** Capture the original timeout tasks so tests can run them even after cancellation. */
final class ManualResourceTimers extends ScheduledThreadPoolExecutor implements AutoCloseable {
    final List<Runnable> callbacks = new ArrayList<>();
    final List<ScheduledFuture<?>> timers = new ArrayList<>();

    ManualResourceTimers() { super(1); }

    @Override public ScheduledFuture<?> schedule(Runnable task, long delay, TimeUnit unit) {
        assertEquals(150, unit.toMillis(delay));
        var timer = super.schedule(task, 1, TimeUnit.DAYS);
        callbacks.add(task);
        timers.add(timer);
        return timer;
    }

    @Override public void close() { shutdownNow(); }
}
