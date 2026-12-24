// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;

/** Process-local wakeups. A hint never grants access to a tab or bypasses peer validation. */
public final class CdpServiceCoordinator {
    private static final Gate GATE = new Gate();
    private static final class Ui {
        static final Handler MAIN = new Handler(Looper.getMainLooper());
    }

    private CdpServiceCoordinator() {}

    static long attempt() { return GATE.generation(); }
    static void unavailable(long attempt) { GATE.failed(attempt); }
    public static void signal() { GATE.signal(); }

    public static void awaitRetry(long timeoutMs) throws InterruptedException {
        GATE.await(timeoutMs);
    }

    /** Always dispatch asynchronously on main, including already signalled and expired waits. */
    public static void onRetry(Runnable retry, long timeoutMs) {
        Handler main = Ui.MAIN;
        Runnable timeout = () -> {
            if (GATE.expire(retry)) retry.run();
        };
        if (!GATE.register(retry, () -> {
            main.removeCallbacks(timeout);
            main.post(retry);
        })) {
            main.post(retry);
        } else if (!main.postDelayed(timeout, timeoutMs)) {
            GATE.expire(retry);
        }
    }

    static final class Gate {
        private record Pending(Runnable key, Runnable wake) {}
        private final ArrayList<Pending> pending = new ArrayList<>();
        private long generation;
        private boolean ready;

        synchronized long generation() { return generation; }

        synchronized void failed(long attempt) {
            if (generation == attempt) ready = false;
        }

        synchronized boolean register(Runnable key, Runnable wake) {
            if (ready) return false;
            pending.add(new Pending(key, wake));
            return true;
        }

        synchronized boolean expire(Runnable key) {
            return pending.removeIf(wait -> wait.key == key);
        }

        void signal() {
            Pending[] dispatch;
            synchronized (this) {
                generation++;
                ready = true;
                notifyAll();
                if (pending.isEmpty()) return;
                dispatch = pending.toArray(new Pending[0]);
                pending.clear();
            }
            for (Pending wait : dispatch) wait.wake.run();
        }

        synchronized void await(long timeoutMs) throws InterruptedException {
            long remaining = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            long end = System.nanoTime() + remaining;
            long before = generation;
            while (!ready && generation == before && remaining > 0) {
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
                remaining = end - System.nanoTime();
            }
        }
    }
}
