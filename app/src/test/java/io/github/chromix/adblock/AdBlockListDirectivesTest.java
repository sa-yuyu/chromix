// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockListDirectivesTest {
    @Test public void evaluatesGroupedExpressionsAndStandardPrecedence() throws Exception {
        assertTrue(AdBlockListDirectives.condition("(env_chromium && env_mobile) || env_safari"));
        assertTrue(AdBlockListDirectives.condition("!(env_firefox || env_safari)"));
        assertFalse(AdBlockListDirectives.condition("!(env_chromium && env_mobile)"));
        assertTrue(AdBlockListDirectives.condition("env_chromium || env_firefox && env_desktop"));
        assertFalse(AdBlockListDirectives.condition("(env_chromium || env_safari) && env_desktop"));
        assertTrue(AdBlockListDirectives.condition("env_chromium && (env_firefox || env_mobile)"));
        assertTrue(AdBlockListDirectives.condition("((env_chromium))"));
        assertTrue(AdBlockListDirectives.condition("!env_firefox&&env_mobile"));
        assertTrue(AdBlockListDirectives.condition("!!env_chromium"));
        assertFalse(AdBlockListDirectives.condition("! ( env_chromium || env_safari )"));
    }

    @Test public void rejectsInvalidConditionSyntaxAndExcessiveNesting() {
        String[] invalid = {
                "",
                "   ",
                "()",
                "(env_chromium",
                "env_chromium)",
                "env_chromium &&",
                "&& env_chromium",
                "env_chromium || && env_mobile",
                "env_chromium env_mobile",
                "env_chromium & env_mobile",
                "env_chromium | env_mobile",
                "env-chromium",
                "env_chromium || )",
                "(",
                "!",
                "(".repeat(65) + "env_chromium" + ")".repeat(65)
        };
        for (String expr : invalid) {
            assertThrows("expected rejection for: " + expr, IOException.class,
                    () -> AdBlockListDirectives.condition(expr));
        }
    }

    @Test public void validateCustomRulesUsesGroupedConditionParser() {
        AdBlockListDirectives.validateCustomRules(
                "!#if (env_chromium && env_mobile) || env_safari\n||ads.test^\n!#endif\n");
        assertThrows(IllegalArgumentException.class, () ->
                AdBlockListDirectives.validateCustomRules("!#if (env_chromium && env_mobile\n||ads.test^\n!#endif\n"));
    }
}
