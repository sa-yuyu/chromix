// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;

public final class BrowserTabsTest {
    private final Object first = new Object();
    private final Object second = new Object();
    private final List<BrowserTabs.Tab> snapshot = List.of(
            new BrowserTabs.Tab(first, null, true), new BrowserTabs.Tab(second, null, false));

    @Test public void onlyTheConfirmedModelCanClose() {
        List<Object> live = List.of(first, second);
        assertEquals(live, BrowserTabs.confirmedTabs(snapshot, live.size(), live::get, t -> null, false));
        for (List<Object> changed : List.of(List.of(first), List.of(first, second, new Object()),
                List.of(second, first), List.of(first, new Object()))) {
            assertThrows(IllegalStateException.class,
                    () -> BrowserTabs.confirmedTabs(snapshot, changed.size(), changed::get, t -> null, false));
        }
    }

    @Test public void neverAcceptAnEmptyListOrAReplacedInstance() {
        assertThrows(IllegalStateException.class, () -> BrowserTabs.confirmedTabs(List.of(), 0, i -> null, t -> null, false));
        var row = new BrowserTabs.Tab(new String("same title"), null, false);
        assertThrows(IllegalStateException.class,
                () -> BrowserTabs.confirmedTabs(List.of(row), 1, i -> new String("same title"), t -> null, false));
    }

    @Test public void regularListAndBulkCloseExcludeGroups() {
        Object id = new Object();
        var mixed = List.of(snapshot.get(0), new BrowserTabs.Tab(second, id, true));
        List<Object> live = List.of(first, second);
        assertTrue(BrowserTabs.visible(false, null, null));
        assertFalse(BrowserTabs.visible(false, null, id));
        assertTrue(BrowserTabs.visible(false, id, id));
        assertFalse(BrowserTabs.visible(false, id, new Object()));
        assertFalse(BrowserTabs.visible(false, id, null));
        assertEquals(List.of(first), BrowserTabs.confirmedTabs(mixed, 2, live::get, t -> t == first ? null : id, false));
        assertEquals(live, BrowserTabs.confirmedTabs(mixed, 2, live::get, t -> t == first ? null : id, true));
        assertThrows(IllegalStateException.class,
                () -> BrowserTabs.confirmedTabs(List.of(mixed.get(1)), 1, i -> second, t -> id, false));
    }

    @Test public void closeAllKeepsOneNewTabAndEveryGroupedTab() {
        Object added = new Object(), id = new Object(), member = new Object();
        var grouped = new BrowserTabs.Tab(member, id, false);
        java.util.function.Function<Object, Object> groupOf = t -> t == member ? id : null;
        for (var rows : List.of(snapshot.subList(0, 1), snapshot, List.of(snapshot.get(0), grouped, snapshot.get(1)))) {
            var live = new java.util.ArrayList<>();
            for (var row : rows) live.add(row.handle());
            var targets = BrowserTabs.confirmedTabs(rows, live.size(), live::get, groupOf, false);
            live.add(1, added);
            BrowserTabs.checkReplacement(rows, added, live.size(), live::get, groupOf);
            live.removeAll(targets);
            assertEquals(rows.contains(grouped) ? List.of(added, member) : List.of(added), live);
        }
    }

    @Test public void rejectFailedReusedOrGroupedReplacementAndConcurrentChanges() {
        Object added = new Object(), id = new Object();
        List<Object> live = List.of(first, second, added);
        assertThrows(IllegalStateException.class,
                () -> BrowserTabs.checkReplacement(snapshot, null, 2, live::get, t -> null));
        assertThrows(IllegalStateException.class,
                () -> BrowserTabs.checkReplacement(snapshot, first, 3, live::get, t -> null));
        for (Object grouped : live) {
            assertThrows(IllegalStateException.class, () -> BrowserTabs.checkReplacement(
                    snapshot, added, 3, live::get, t -> t == grouped ? id : null));
        }
        for (var changed : List.of(List.of(first, added), List.of(first, second, added, new Object()),
                List.of(first, new Object(), added), List.of(second, first, added), List.of(first, added, added))) {
            assertThrows(IllegalStateException.class,
                    () -> BrowserTabs.checkReplacement(snapshot, added, changed.size(), changed::get, t -> null));
        }
    }

    @Test public void closeGroupOnlyAcceptsTheConfirmedRegularGroup() {
        Object id = new Object(), other = new Object(), third = new Object(), fourth = new Object();
        var mixed = List.of(snapshot.get(0), new BrowserTabs.Tab(second, id, false),
                new BrowserTabs.Tab(third, id, false), new BrowserTabs.Tab(fourth, other, false));
        List<Object> live = List.of(first, second, third, fourth);
        java.util.function.Function<Object, Object> groupOf = t -> mixed.get(live.indexOf(t)).group();
        assertEquals(List.of(second, third), BrowserTabs.confirmedTabs(mixed, 4, live::get, groupOf, false, id));
        assertThrows(IllegalStateException.class,
                () -> BrowserTabs.confirmedTabs(mixed, 4, live::get, groupOf, false, new Object()));
        assertThrows(IllegalStateException.class,
                () -> BrowserTabs.confirmedTabs(mixed, 4, live::get, groupOf, true, id));
        assertThrows(IllegalStateException.class,
                () -> BrowserTabs.confirmedTabs(mixed, 4, live::get, t -> t == first ? id : groupOf.apply(t), false, id));
    }

    @Test public void closeAllGroupsIncludesOnlyMembersAndRejectsStaleSnapshots() {
        Object a = new Object(), b = new Object(), third = new Object(), fourth = new Object();
        List<Object> live = List.of(first, second, third, fourth);
        var mixed = List.of(snapshot.get(0), new BrowserTabs.Tab(second, a, false),
                new BrowserTabs.Tab(third, a, false), new BrowserTabs.Tab(fourth, b, false));
        java.util.function.Function<Object, Object> groupOf = t -> mixed.get(live.indexOf(t)).group();
        assertEquals(List.of(second, third, fourth), BrowserTabs.confirmedGroups(mixed, 4, live::get, groupOf));
        assertThrows(IllegalStateException.class, () -> BrowserTabs.confirmedGroups(snapshot, 2, live::get, t -> null));
        assertThrows(IllegalStateException.class, () -> BrowserTabs.confirmedGroups(mixed, 3, live::get, groupOf));
        assertThrows(IllegalStateException.class, () -> BrowserTabs.confirmedGroups(mixed, 4, live::get,
                t -> t == first ? b : groupOf.apply(t)));
        assertThrows(IllegalStateException.class, () -> BrowserTabs.confirmedGroups(mixed, 4, live::get,
                t -> t == fourth ? a : groupOf.apply(t)));
    }

    @Test public void explicitNewTabFlagDistinguishesInternalFromHttpNewtabHost() {
        var internal = new BrowserTabs.Page("New tab", "newtab", null, true);
        var httpSite = new BrowserTabs.Page("Site", "newtab", null, false);
        assertTrue(internal.isNewTab());
        assertFalse(httpSite.isNewTab());
        assertEquals("newtab", httpSite.domain());
        assertTrue(new BrowserTabs.Page("Legacy", "newtab", null).isNewTab());
    }

    @Test public void regroupingDuringConfirmationInvalidatesTheBatch() {
        Object id = new Object();
        List<Object> live = List.of(first, second);
        assertThrows(IllegalStateException.class,
                () -> BrowserTabs.confirmedTabs(snapshot, 2, live::get, t -> t == second ? id : null, false));
    }
}
