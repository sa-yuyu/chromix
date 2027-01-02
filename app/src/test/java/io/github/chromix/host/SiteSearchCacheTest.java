// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.HashMap;
import org.junit.Test;
import static io.github.chromix.host.SiteSearchCache.KEY;
import static org.junit.Assert.*;

public final class SiteSearchCacheTest {
    @Test public void restoresEachStartingStateAndLeavesOtherFlagsAlone() throws Exception {
        for (Boolean initial : new Boolean[]{null, false, true}) {
            HashMap<String, Boolean> flags = new HashMap<>();
            flags.put("other", false);
            if (initial != null) flags.put(KEY, initial);
            var original = new HashMap<>(flags);
            var override = SiteSearchCache.apply(flags, KEY, () -> {
                assertFalse(Thread.holdsLock(flags));
                return flags.get(KEY);
            });
            assertTrue(flags.get(KEY));
            assertFalse(flags.get("other"));
            override.restore();
            assertEquals(original, flags);
        }
    }

    @Test public void rejectsOtherKeysAndRollsBackFailedVerification() {
        HashMap<String, Boolean> flags = new HashMap<>();
        assertThrows(IllegalStateException.class, () -> SiteSearchCache.apply(flags, "other", () -> true));
        assertThrows(IllegalStateException.class, () -> SiteSearchCache.apply(flags, KEY, () -> false));
        assertTrue(flags.isEmpty());
        flags.put(KEY, false);
        assertThrows(IllegalAccessException.class, () -> SiteSearchCache.apply(flags, KEY, () -> {
            throw new IllegalAccessException();
        }));
        assertFalse(flags.get(KEY));
    }

    @Test public void restoreRespectsSubsequentHostChanges() throws Exception {
        HashMap<String, Boolean> flags = new HashMap<>();
        var override = SiteSearchCache.apply(flags, KEY, () -> true);
        flags.put(KEY, false);
        override.restore();
        assertEquals(Boolean.FALSE, flags.get(KEY));
        override = SiteSearchCache.apply(flags, KEY, () -> true);
        flags.clear();
        override.restore();
        assertTrue(flags.isEmpty());
    }
}
