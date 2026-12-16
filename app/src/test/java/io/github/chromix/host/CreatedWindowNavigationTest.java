package io.github.chromix.host;

import org.junit.Test;
import static org.junit.Assert.*;

public final class CreatedWindowNavigationTest {
    @Test public void skippedNoopenerDoesNotMarkTheNextWindow() {
        var order = new CreatedWindowNavigation.CallbackOrder();
        Object owner = new Object();
        for (int i = 0; i < 2; i++) {
            assertFalse(order.onAdd(owner));
            order.addedWithoutOpener(owner);
            assertTrue(order.onResume(owner));
        }
        for (int i = 0; i < 2; i++) {
            assertFalse(order.onResume(owner));
            assertTrue(order.onAdd(owner));
        }
    }

    @Test public void pairsOnlyWithinOneTurnAndOnTheSameDelegate() {
        var order = new CreatedWindowNavigation.CallbackOrder();
        Object a = new String("delegate"), b = new String("delegate");
        order.addedWithoutOpener(a);
        assertFalse(order.onResume(b));
        assertTrue(order.onResume(a));
        assertTrue(order.onAdd(b));
        assertFalse(order.onResume(a));
        order.addedWithoutOpener(b);
        order.clear();
        assertFalse(order.onAdd(a));
        assertFalse(order.onResume(b));
    }
}
