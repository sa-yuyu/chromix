// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix;

import org.junit.Test;
import static org.junit.Assert.*;

public final class EditorStateTest {
    @Test public void undoRestoresCleanStateButReopenedFailedSaveStillNeedsConfirmation() {
        var normal = new EditorState("original", false);
        assertTrue(normal.dirty("edit"));
        assertFalse(normal.dirty("original"));
        assertTrue(new EditorState("original", true).dirty("original"));
    }
}
