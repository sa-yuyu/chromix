// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.script.ScriptEarlyRuntime.Prepared;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One refresh's preparation result. Each registration step supplies its own live entries. */
record ScriptRegistrationPlan(Set<String> selectedIds, Set<String> failedIds,
        List<Prepared> toInstall, ScriptPreparation.PrepareResult preparationError) {
    ScriptRegistrationPlan {
        selectedIds = Set.copyOf(selectedIds);
        failedIds = Set.copyOf(failedIds);
        toInstall = List.copyOf(toInstall);
    }

    static Map<String, ScriptStore.Entry> select(List<ScriptStore.Entry> entries) {
        Map<String, ScriptStore.Entry> selected = new LinkedHashMap<>();
        for (ScriptStore.Entry entry : entries) {
            if (entry.enabled && entry.script.limitations.isEmpty() && entry.script.preRegisterBody()) {
                selected.put(entry.id, entry);
            }
        }
        return selected;
    }

    // Unchanged scripts have no installation. Replacements keep their old entry until their turn.
    List<Prepared> toRemove(Collection<Prepared> active) {
        List<Prepared> removed = new ArrayList<>(active);
        removed.removeIf(old -> selectedIds.contains(old.entry.id) && !failedIds.contains(old.entry.id));
        return removed;
    }

    // A failed installation can leave the previous entry active under the same script ID.
    Set<Prepared> pending(Collection<Prepared> active) {
        Set<Prepared> pending = new LinkedHashSet<>(toInstall);
        pending.retainAll(new HashSet<>(active));
        pending.addAll(active);
        return pending;
    }
}
