// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptPreparationTest {
    @Test public void reuseRequiresIdenticalCodePolicyAndValues() throws Exception {
        String source = "// ==UserScript==\n// @name Test\n// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
        var entry = new ScriptStore.Entry("one", source, true, "", 1);
        var prepared = new ScriptEarlyRuntime.Prepared(entry);
        prepared.policy = "old policy";
        prepared.values = "{}";
        assertTrue(ScriptPreparation.unchanged(prepared, entry, "old policy", "{}"));
        assertFalse(ScriptPreparation.unchanged(prepared, entry, "new policy", "{}"));
        assertFalse(ScriptPreparation.unchanged(prepared, entry, "old policy", "{\"k\":1}"));
        var edited = new ScriptStore.Entry("one", source + "\nvoid 1;", true, "", 1);
        assertFalse(ScriptPreparation.unchanged(prepared, edited, "old policy", "{}"));
        assertFalse(ScriptPreparation.unchanged(null, entry, "old policy", "{}"));
    }
}
