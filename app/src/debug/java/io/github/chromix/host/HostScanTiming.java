// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import android.util.Log;

import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** One resolver run. Ownership passes from the worker to the main thread via Handler.post. */
final class HostScanTiming {
    static void startup(String event) { Log.i("Chromix", "HOST_INIT " + event); }

    private final LongSupplier clock;
    private final StringBuilder stages = new StringBuilder();
    private final long start;
    private long last;
    private long indexStart;

    HostScanTiming() { this(System::nanoTime); }

    HostScanTiming(LongSupplier clock) {
        this.clock = clock;
        start = last = clock.getAsLong();
    }

    void mark(String name) {
        long now = clock.getAsLong();
        append(name, now - last);
        last = now;
    }

    Consumer<String> dexSteps() {
        return name -> {
            // The shared index is lazy. Charge it only once, outside its first caller.
            if ("indexStart".equals(name)) {
                indexStart = clock.getAsLong();
            } else if ("indexMethods".equals(name)) {
                long elapsed = clock.getAsLong() - indexStart;
                last += elapsed;
                append(name, elapsed);
            } else {
                mark(name);
            }
        };
    }

    private void append(String name, long nanos) {
        stages.append(' ').append(name).append('=').append(nanos / 1000);
    }

    String summary() {
        return "HOST_SCAN_US" + stages + " total=" + ((last - start) / 1000);
    }

    void finish() {
        mark("complete");
        Log.i("Chromix", summary());
    }
}
