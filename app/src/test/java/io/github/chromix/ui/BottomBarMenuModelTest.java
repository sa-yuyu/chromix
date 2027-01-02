// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.junit.Test;
import static org.junit.Assert.*;

public class BottomBarMenuModelTest {
    int position = 42;
    boolean inserted = true;
    List<String> model;

    private Object build(Supplier<Object> builder) throws Exception {
        return BottomBarMenuModel.build(this, getClass().getDeclaredField("position"),
                getClass().getDeclaredField("inserted"), getClass().getDeclaredField("model"), builder);
    }

    private void readabilityUpdate() {
        if (!inserted && position != -1) model.add(position, "read aloud");
    }

    @Test public void firstMenuAndRebuildPublishTheSameListUsedByTheListener() throws Exception {
        for (int size : new int[]{7, 16}) {
            var next = new ArrayList<>(java.util.Collections.nCopies(size, "item"));
            List<String> previous = model;
            assertSame(next, build(() -> {
                assertFalse(inserted);
                assertEquals(-1, position);
                position = size;
                return next;
            }));
            readabilityUpdate();
            assertEquals("read aloud", next.get(size));
            if (previous != null) assertEquals(8, previous.size());
        }
    }

    @Test public void failedBuildDoesNotLeaveAnActiveInsertionIndex() throws Exception {
        assertThrows(IllegalStateException.class, () -> build(() -> {
            position = 16;
            throw new IllegalStateException();
        }));
        readabilityUpdate();
        assertEquals(-1, position);
        assertThrows(NullPointerException.class, () -> build(() -> { position = 7; return null; }));
        readabilityUpdate();
        assertEquals(-1, position);
    }

    @Test public void postBuildExtractionFailureDismissesDelegateOnce() {
        int[] dismissed = {0};
        Object delegate = new Object();
        assertEquals("ok", BottomBarMenuModel.extractOrDismiss(delegate, () -> "ok", d -> dismissed[0]++));
        assertEquals(0, dismissed[0]);
        assertThrows(IllegalStateException.class, () -> BottomBarMenuModel.extractOrDismiss(delegate, () -> {
            throw new IllegalStateException("extract boom");
        }, d -> {
            assertSame(delegate, d);
            dismissed[0]++;
        }));
        assertEquals(1, dismissed[0]);
        BottomBarMenuModel.dismissDelegate(null);
    }
}
