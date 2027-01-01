// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.test.InstrumentationTestCase;
import android.view.View;
import android.widget.EditText;
import android.widget.PopupWindow;

public final class OmniboxEngineDropdownDeviceTest extends InstrumentationTestCase {
    private static final class Menu extends PopupWindow {
        boolean dismissed;

        @Override public void dismiss() { dismissed = true; }
    }

    public void testEditingClosesMenuWithoutChangingFocusOrText() throws Throwable {
        runTestOnUiThread(() -> {
            var context = getInstrumentation().getTargetContext();
            EditText editor = new EditText(context);
            View icon = new View(context);
            editor.setText("abc");
            assertTrue(editor.requestFocus());
            var menu = new Menu();
            var watch = OmniboxEngineDropdown.watchEditor(editor, icon, 0, menu);
            editor.setSelection(1);
            assertTrue(watch.onPreDraw());
            assertFalse(menu.dismissed);
            editor.getText().replace(1, 2, "中");
            assertTrue(watch.onPreDraw());
            assertTrue(menu.dismissed);
            assertTrue(editor.hasFocus());
            assertEquals("a中c", editor.getText().toString());

            var next = new Menu();
            var reopened = OmniboxEngineDropdown.watchEditor(editor, icon, 0, next);
            editor.getText().clear();
            assertTrue(reopened.onPreDraw());
            assertTrue(next.dismissed);
            assertTrue(editor.hasFocus());

            var moved = new Menu();
            assertTrue(OmniboxEngineDropdown.watchEditor(editor, icon, 80, moved).onPreDraw());
            assertTrue(moved.dismissed);
        });
    }
}
