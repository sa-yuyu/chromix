package io.github.chromix.script;

import org.junit.Test;
import static org.junit.Assert.*;

public final class DeferredScriptTest {
    private static DeferredScript pending() {
        return new DeferredScript(new ScriptStore.Entry("test", "// ==UserScript==\n// @name Test\n"
                + "// @match https://example.org/*\n// ==/UserScript==\n", true));
    }

    @Test public void duplicateReadinessAndUnknownRepliesNeverReplayEvaluation() {
        for (var result : new DeferredScript.Result[]{DeferredScript.Result.SUCCESS, DeferredScript.Result.FAILED}) {
            DeferredScript task = pending();
            assertTrue(task.begin());
            assertFalse(task.begin());
            assertFalse(task.retry(result));
            assertFalse(task.begin());
        }
    }

    @Test public void onlyPreSendFailuresCanRetryAndRetriesAreBounded() {
        DeferredScript task = pending();
        for (int attempt = 1; attempt <= 3; attempt++) {
            assertTrue(task.begin());
            assertEquals(attempt < 3, task.retry(DeferredScript.Result.NOT_SENT));
        }
        assertFalse(task.begin());
    }

    @Test public void timeoutWhileCreatingWorldPreventsRetry() {
        DeferredScript task = pending();
        assertTrue(task.begin());
        task.cancelled = true;
        assertFalse(task.retry(DeferredScript.Result.NOT_SENT));
        assertFalse(task.begin());
    }
}
