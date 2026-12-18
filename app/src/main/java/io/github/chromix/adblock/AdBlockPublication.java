// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * One preparation is in flight at a time. The queued callback and shutdown cleanup
 * compete for ownership, so removing callbacks cannot strand an unpublished engine.
 */
final class AdBlockPublication<T> {
    private final AtomicReference<T> pending = new AtomicReference<>();
    private final Consumer<T> discard;

    AdBlockPublication(Consumer<T> discard) { this.discard = discard; }

    void submit(T result, Predicate<Runnable> post, Consumer<T> complete) {
        if (!pending.compareAndSet(null, result)) {
            discard.accept(result);
            throw new IllegalStateException("Overlapping filter preparations");
        }
        if (!post.test(() -> {
            if (pending.compareAndSet(result, null)) complete.accept(result);
        })) discardPending();
    }

    // Called on the preparation executor after the last submit.
    void discardPending() {
        T result = pending.getAndSet(null);
        if (result != null) discard.accept(result);
    }

    static boolean accepts(long generation, long current, AdBlockPreparation.Kind kind,
                           boolean previousStillAvailable) {
        if (generation != current) return false;
        return switch (kind) {
            case CONFIGURE, UNCHANGED -> previousStillAvailable;
            case REPLACE, CACHE_ONLY, FAILED -> true;
        };
    }
}
