package io.github.chromix.ui;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class ChromeOmniboxHooksTest {
    private static Map<Object,Object> first() {
        return new HashMap<>(Map.of("header", "Recent", "separator", 2, "size", 3));
    }

    private static void restyle(Map<Object,Object> first, List<Map<Object,Object>> kept) {
        ChromeOmniboxHooks.restyleGroup(first, kept, "position", "divider", "separator",
                "header", "index", "size");
    }

    @Test public void hidingFirstMovesTitleAndSeparatorToSingleRemainingRow() {
        Map<Object,Object> row = new HashMap<>();
        restyle(first(), List.of(row));
        assertEquals(Map.of("position", 3, "divider", false, "separator", 2, "header", "Recent",
                "index", 0, "size", 1), row);
    }

    @Test public void hidingMiddleKeepsFirstAndLastRoles() {
        Map<Object,Object> first = first();
        Map<Object,Object> last = new HashMap<>();
        restyle(first, List.of(first, last));
        assertEquals(Map.of("position", 1, "divider", true, "separator", 2, "header", "Recent",
                "index", 0, "size", 2), first);
        assertEquals(Map.of("position", 2, "divider", false, "index", 1, "size", 2), last);
    }

    @Test public void emptyGroupLeavesNoStandaloneTitleRow() {
        List<Map<Object,Object>> kept = List.of();
        restyle(first(), kept);
        assertTrue(kept.isEmpty());
    }
}
