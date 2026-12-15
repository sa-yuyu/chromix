package io.github.chromix.host;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.List;

/** Chrome restores the first pending tab synchronously and uses saved indices for tab strip order. */
record StartupTabQueue(Field store, Field pending, Field url, Field privacy, Field merged) {
    static final List<String> KEYS = List.of("startup_store", "startup_pending", "startup_url", "startup_privacy", "startup_merge");
    private static final int REGULAR = 1; // Chromium TriState.FALSE

    boolean preferSaved(Object orchestrator, String homepage) throws IllegalAccessException {
        if (!store.getDeclaringClass().isInstance(orchestrator)) return true;
        Object owner = store.get(orchestrator);
        if (!pending.getDeclaringClass().isInstance(owner) || !(pending.get(owner) instanceof ArrayDeque<?> queue))
            return true; // Unknown storage backend: leave Chrome's restore policy untouched.
        return promote(queue, homepage);
    }

    private <T> boolean promote(ArrayDeque<T> queue, String homepage) throws IllegalAccessException {
        var iterator = queue.iterator();
        while (iterator.hasNext()) {
            T entry = iterator.next();
            if (!url.getDeclaringClass().isInstance(entry)) return true;
            if (privacy.getByte(entry) != REGULAR || merged.getBoolean(entry) || !homepage.equals(url.get(entry))) continue;
            if (queue.peekFirst() != entry) {
                iterator.remove();
                queue.addFirst(entry);
            }
            return true;
        }
        return false;
    }
}
