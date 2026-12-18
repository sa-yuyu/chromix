package io.github.chromix.script;

import java.util.List;
import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptManagementTest {
    private static ScriptStore.Entry script(String name, boolean enabled, long time) {
        String source = "// ==UserScript==\n// @name " + name + "\n// @author Writer\n"
                + "// @match https://example.test/*\n// ==/UserScript==\n";
        return new ScriptStore.Entry(name, source, enabled, "", time);
    }

    @Test public void saveUsesCurrentToggleButRejectsChangedSourceReinstallAndDeletion() {
        var initial = script("Alpha", true, 1);
        assertTrue(ScriptStore.editedEnabled(null, null));
        assertFalse(ScriptStore.editedEnabled(initial, script("Alpha", false, 1)));
        var edited = new ScriptStore.Entry(initial.id, initial.script.source + "// edit", true, "", 1);
        for (var current : new ScriptStore.Entry[]{edited, script("Alpha", true, 2), null})
            assertThrows(ScriptStore.EditConflict.class, () -> ScriptStore.editedEnabled(initial, current));
    }

    @Test public void delayedFailureCannotDescribeNewContentOrClearTheNextInstall() {
        var jobs = new ScriptInstalls();
        var original = script("Alpha", true, 1);
        var old = jobs.start(original, false);
        var latest = script("Alpha", true, 2);
        assertNull(jobs.forEntry(latest));
        var next = jobs.start(latest, true);
        assertNotNull(next);
        assertFalse(jobs.finish(old, original, latest, "obsolete"));
        assertSame(next, jobs.forEntry(latest));
        assertTrue(jobs.finish(next, latest, latest, "done"));
        assertEquals("done", jobs.forEntry(latest).message);
    }

    @Test public void staleCompletionAfterEditOrDeleteIsDiscarded() {
        var jobs = new ScriptInstalls();
        var first = script("Alpha", true, 1);
        var second = script("Alpha", true, 2);
        assertFalse(jobs.finish(jobs.start(first, false), first, second, "failure"));
        assertNull(jobs.forEntry(second));
        assertFalse(jobs.finish(jobs.start(second, true), second, null, "success"));
        assertNull(jobs.forEntry(second));
    }

    @Test public void runningOfferStaysVisibleAndCountedWithoutBeingScheduledTwice() {
        var jobs = new ScriptInstalls();
        var alpha = script("Alpha", false, 1);
        var beta = script("Beta", true, 2);
        var offer = new ScriptUpdateController.UpdateState(alpha, new ScriptRemote.Check("2", "next", ""), null);
        var task = jobs.start(alpha, false);
        assertNull(jobs.start(alpha, false));
        var catalog = ScriptCatalog.snapshot(List.of(beta, alpha), e -> e == alpha ? offer : null, jobs::forEntry);
        var visible = catalog.visible(2, "", 0, Locale.ENGLISH);
        assertEquals(1, catalog.available());
        assertEquals(catalog.available(), visible.size());
        assertSame(task, visible.get(0).install());
        assertFalse(visible.get(0).ready());
        assertTrue(jobs.finish(task, alpha, alpha, "failed"));
        var retry = ScriptCatalog.snapshot(List.of(alpha), e -> offer, jobs::forEntry);
        assertTrue(retry.rows().get(0).ready());
    }

    @Test public void togglesRetainSearchAndSortWithoutChangingTheOldSnapshot() {
        var a = script("Alpha", true, 1);
        var b = script("Beta", true, 2);
        var initial = ScriptCatalog.snapshot(List.of(b, a), e -> null, e -> null);
        var changed = ScriptCatalog.snapshot(List.of(b, script("Alpha", false, 1)), e -> null, e -> null);
        assertEquals(2, initial.enabled());
        assertEquals(1, changed.enabled());
        assertEquals(1, initial.visible(1, "ALP", 1, Locale.ENGLISH).size());
        assertTrue(changed.visible(1, "ALP", 1, Locale.ENGLISH).isEmpty());
        assertFalse(changed.visible(0, "writer", 1, Locale.ENGLISH).get(0).entry().enabled);
        assertSame(b, changed.visible(0, "", 2, Locale.ENGLISH).get(0).entry());
    }
}
