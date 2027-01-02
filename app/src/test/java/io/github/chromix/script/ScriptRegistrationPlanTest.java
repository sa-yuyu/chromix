// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import static org.junit.Assert.*;

import io.github.chromix.script.ScriptEarlyRuntime.Prepared;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public final class ScriptRegistrationPlanTest {
    private static ScriptStore.Entry entry(String id, boolean enabled, String runAt) {
        return new ScriptStore.Entry(id, "// ==UserScript==\n// @name " + id
                + "\n// @match <all_urls>\n// @run-at " + runAt + "\n// ==/UserScript==\nvoid 0;", enabled);
    }

    private static Prepared prepared(String id) {
        return new Prepared(entry(id, true, "document-start"));
    }

    @Test public void selectsOnlySupportedEarlyBodiesInStoreOrder() {
        var body = entry("z", true, "document-body");
        var start = entry("a", true, "document-start");
        var selected = ScriptRegistrationPlan.select(List.of(body,
                entry("disabled", false, "document-start"),
                entry("late", true, "document-end"),
                entry("unsupported", true, "document-start\n// @inject-into invalid"), start));
        assertEquals(List.of(body, start), new ArrayList<>(selected.values()));
    }

    @Test public void duplicateIdUsesLatestEligibleEntryAtFirstPosition() {
        var first = entry("one", true, "document-start");
        var other = entry("two", true, "document-body");
        var replacement = entry("one", true, "document-body");
        var selected = ScriptRegistrationPlan.select(List.of(first, other, replacement));
        assertEquals(List.of(replacement, other), new ArrayList<>(selected.values()));
    }

    @Test public void emptySelectionRemovesAllActiveEntriesInSnapshotOrder() {
        var selected = ScriptRegistrationPlan.select(List.of());
        var plan = new ScriptRegistrationPlan(selected.keySet(), Set.of(), List.of(), null);
        var active = List.of(prepared("b"), prepared("a"));
        assertEquals(active, plan.toRemove(active));
        assertTrue(plan.toRemove(List.of()).isEmpty());
        assertTrue(plan.pending(List.of()).isEmpty());
    }

    @Test public void deferredAndNewFailuresRemoveOnlyAffectedRegistrations() {
        var deferred = prepared("deferred");
        var failed = prepared("failed");
        var unchanged = prepared("unchanged");
        var added = prepared("added");
        var error = new ScriptPreparation.PrepareResult("dependency", null, true, 100, 1, true);
        var previous = ScriptPreparationState.NONE.failed(Set.of("deferred"), error, 0).state();
        var selected = ScriptRegistrationPlan.select(List.of(
                deferred.entry, failed.entry, unchanged.entry, added.entry));
        var failedIds = new HashSet<String>();
        previous.deferScripts(selected.keySet(), failedIds);
        failedIds.add("failed");
        var plan = new ScriptRegistrationPlan(selected.keySet(), failedIds, List.of(added), error);
        selected.clear();
        failedIds.clear();

        assertEquals(List.of(deferred, failed), plan.toRemove(List.of(deferred, unchanged, failed)));
        assertEquals(Set.of("deferred", "failed"), plan.failedIds());
        assertSame(error, plan.preparationError());
        assertEquals(List.of(added), plan.toInstall());
        assertEquals(List.of(added, unchanged), new ArrayList<>(plan.pending(List.of(unchanged, added))));
    }

    @Test public void repairUsesLiveIdentitiesAfterPartialReplacementAndPreservesInstallOrder() {
        var old = prepared("updated");
        old.hasBase = true;
        old.valuesRevision = 8;
        var updated = new Prepared(old.entry, old.realm, old);
        updated.hasBase = true;
        updated.valuesRevision = 9;
        var kept = prepared("kept");
        var failedReplacement = new Prepared(kept.entry);
        var added = prepared("added");
        var deleted = prepared("deleted");
        var plan = new ScriptRegistrationPlan(Set.of("updated", "kept", "added"), Set.of(),
                List.of(updated, failedReplacement, added), null);

        assertEquals(List.of(deleted), plan.toRemove(List.of(old, deleted, kept)));
        var pending = plan.pending(List.of(kept, added, updated));
        assertEquals(List.of(updated, added, kept), new ArrayList<>(pending));
        assertTrue(updated.sharesBase(old));
        assertEquals(9, pending.iterator().next().valuesRevision);
        assertEquals(8, old.valuesRevision);
    }
}
