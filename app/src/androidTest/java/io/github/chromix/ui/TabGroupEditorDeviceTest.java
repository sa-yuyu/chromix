// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.view.ViewGroup;
import io.github.chromix.R;
import java.util.Locale;

public final class TabGroupEditorDeviceTest extends InstrumentationTestCase {
    public void testCreateAndEditSharePaletteAndKeepADraft() throws Throwable {
        runTestOnUiThread(() -> {
            Context app = getInstrumentation().getTargetContext();
            for (Locale locale : new Locale[]{Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH}) {
                for (int mode : new int[]{Configuration.UI_MODE_NIGHT_YES, Configuration.UI_MODE_NIGHT_NO}) {
                    Configuration config = new Configuration(app.getResources().getConfiguration());
                    config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | mode;
                    config.setLocale(locale);
                    config.fontScale = 1.3f;
                    Context ctx = app.createConfigurationContext(config);
                    var colors = new TabGroupColors(ctx);
                    String title = ctx.getResources().getQuantityString(R.plurals.tabs_count, 1, 1);
                    var editor = colors.editor(ctx, title, 0);
                    assertEquals(title, editor.title());
                    int width = NativeUi.dp(ctx, 280);
                    editor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(NativeUi.dp(ctx, 220), View.MeasureSpec.AT_MOST));
                    editor.layout(0, 0, width, editor.getMeasuredHeight());
                    ViewGroup body = (ViewGroup) editor.getChildAt(0);
                    int id = 0;
                    View previous = null;
                    for (int line = 1; line < body.getChildCount(); line++) {
                        ViewGroup row = (ViewGroup) body.getChildAt(line);
                        assertTrue(row.getTop() >= editor.name.getBottom());
                        for (int j = 0; j < row.getChildCount(); j++) {
                            View swatch = row.getChildAt(j);
                            assertTrue(swatch.getWidth() >= NativeUi.dp(ctx, 48));
                            assertNotNull(swatch.getContentDescription());
                            assertTrue(swatch.performClick());
                            if (previous != null) assertFalse(previous.isSelected());
                            assertTrue(swatch.isSelected());
                            assertEquals(id++, editor.selected());
                            previous = swatch;
                        }
                    }
                    assertEquals(9, id);
                    editor.name.setText("  Test  ");
                    var edit = colors.editor(ctx, editor.title(), editor.selected());
                    assertEquals("Test", edit.title());
                    assertEquals(8, edit.selected());
                }
            }
        });
    }
}
