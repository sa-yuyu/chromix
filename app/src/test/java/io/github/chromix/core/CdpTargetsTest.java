// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class CdpTargetsTest {
    private record Child(String session, String parent) implements CdpTargets.Link {}

    @Test public void detachCleansOrphansButKeepsReplacementsAndUnrelatedSessions() {
        Map<String, Child> active = new LinkedHashMap<>();
        active.put("b", new Child("b", "a"));
        active.put("a", new Child("a", "missing"));
        active.put("c", new Child("c", ""));
        Map<String, Child> removed = CdpTargets.detachSubtree("missing", active);
        assertEquals(Set.of("missing", "a", "b"), removed.keySet());
        assertNull(removed.get("missing"));
        assertEquals("a", removed.get("b").parent());
        assertEquals(Set.of("c"), active.keySet());
        active.put("a", new Child("a", "c"));
        CdpTargets.detachSubtree("missing", active);
        assertTrue(CdpTargets.detachSubtree("", active).isEmpty());
        assertEquals("c", active.get("a").parent());
        assertEquals(Set.of("a", "c"), active.keySet());
    }
}
