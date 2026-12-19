// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.script.ScriptEarlyRuntime.Prepared;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptRegistrationsTest {
    private static Prepared script(String metadata) {
        String source = "// ==UserScript==\n// @name Test\n// @match <all_urls>\n" + metadata
                + "\n// ==/UserScript==\nvoid 0;";
        Prepared item = new Prepared(new ScriptStore.Entry("one", source, true, "", 1));
        item.source = "launch";
        return item;
    }

    @Test public void initialLateContentIncludesBothValueAndLaunchInTheSameWorld() throws Exception {
        for (String metadata : List.of("// @inject-into content", "// @inject-into content\n// @run-at document-idle",
                "// @sandbox DOM")) {
            Prepared item = script(metadata);
            item.baseSource = "initializer";
            for (Prepared.Part part : item.parts()) {
                var params = ScriptRegistrations.parameters(item, part, true);
                assertEquals("ChromeUserscripts-one", params.getString("worldName"));
                assertTrue(params.getBoolean("runImmediately"));
                assertFalse(ScriptRegistrations.parameters(item, part, false).getBoolean("runImmediately"));
            }
        }
    }

    @Test public void existingFramesNeverReceiveEarlyPageOrTopOnlyScripts() throws Exception {
        for (String metadata : List.of("// @inject-into page", "// @inject-into auto",
                "// @inject-into content\n// @run-at document-start",
                "// @inject-into content\n// @run-at document-body", "// @inject-into content\n// @noframes")) {
            Prepared item = script(metadata);
            assertFalse(metadata, ScriptRegistrations.parameters(item, item.parts().get(0), true)
                    .getBoolean("runImmediately"));
        }
    }
}
