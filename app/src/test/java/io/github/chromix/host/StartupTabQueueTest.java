package io.github.chromix.host;

import java.util.ArrayDeque;
import org.junit.Test;
import static org.junit.Assert.*;

public class StartupTabQueueTest {
    static class Tab {
        final String url;
        final byte privacy;
        final boolean merged;
        Tab(String url, int privacy, boolean merged) {
            this.url = url;
            this.privacy = (byte) privacy;
            this.merged = merged;
        }
    }
    static class Store { final ArrayDeque<Tab> tabs = new ArrayDeque<>(); }
    static class Window { Object store = new Store(); }
    private static StartupTabQueue binding() throws Exception {
        return new StartupTabQueue(Window.class.getDeclaredField("store"), Store.class.getDeclaredField("tabs"),
                Tab.class.getDeclaredField("url"), Tab.class.getDeclaredField("privacy"), Tab.class.getDeclaredField("merged"));
    }

    @Test public void reusesFirstMatchingTabWithoutDeletingUserDuplicates() throws Exception {
        Window window = new Window();
        var tabs = ((Store) window.store).tabs;
        Tab a = new Tab("A", 1, false), b = new Tab("B", 1, false);
        Tab home = new Tab("H", 1, false), other = new Tab("H", 1, false);
        java.util.Collections.addAll(tabs, a, b, home, other);
        assertTrue(binding().preferSaved(window, "H"));
        assertTrue(binding().preferSaved(window, "H"));
        assertArrayEquals(new Tab[]{home, a, b, other}, tabs.toArray());
    }

    @Test public void skipsPrivateUnknownMergedAndPartialMatches() throws Exception {
        Window window = new Window();
        var tabs = ((Store) window.store).tabs;
        assertFalse(binding().preferSaved(window, "H"));
        java.util.Collections.addAll(tabs, new Tab("H", 2, false), new Tab("H", 0, false),
                new Tab("H", 1, true), new Tab("H?other", 1, false));
        Object[] before = tabs.toArray();
        assertFalse(binding().preferSaved(window, "H"));
        assertArrayEquals(before, tabs.toArray());
        window.store = new Object();
        assertTrue(binding().preferSaved(window, "H"));
    }
}
