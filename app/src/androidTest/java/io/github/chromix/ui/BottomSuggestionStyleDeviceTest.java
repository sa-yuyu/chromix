// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.test.InstrumentationTestCase;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

public final class BottomSuggestionStyleDeviceTest extends InstrumentationTestCase {
    private static View row(FrameLayout list, int top, int start, int end) {
        View row = new View(list.getContext());
        list.addView(row);
        row.layout(12, top, 112, top + 48);
        row.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline out) {
                out.setRoundRect(0, start, 100, end, 12);
            }
        });
        row.setClipToOutline(start == 0 || end == 48);
        return row;
    }

    private static Rect outline(View row) {
        Outline out = new Outline();
        row.getOutlineProvider().getOutline(row, out);
        Rect rect = new Rect();
        assertTrue(out.getRect(rect));
        assertEquals(12f, out.getRadius(), 0f);
        return rect;
    }

    public void testReversedGroupAndRestore() throws Throwable {
        runTestOnUiThread(() -> {
            FrameLayout list = new FrameLayout(getInstrumentation().getTargetContext());
            list.layout(0, 0, 124, 96);
            View first = row(list, 48, 0, 60);
            View last = row(list, 0, -12, 48);
            ViewOutlineProvider original = first.getOutlineProvider();
            BottomSuggestionStyle style = new BottomSuggestionStyle(Gravity.TOP);
            Bitmap pixels = Bitmap.createBitmap(124, 96, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(pixels);
            assertTrue(style.draw(canvas, list, 2));
            assertTrue(style.draw(canvas, list, 2));
            assertEquals(new Rect(0, -12, 100, 48), outline(first));
            assertEquals(new Rect(0, 0, 100, 60), outline(last));
            canvas.drawColor(Color.WHITE);
            assertEquals(Color.WHITE, pixels.getPixel(12, 46));
            assertEquals(Color.TRANSPARENT, pixels.getPixel(60, 48));
            assertEquals(Color.WHITE, pixels.getPixel(60, 95));
            style.restore(list);
            assertSame(original, first.getOutlineProvider());
            assertEquals(new Rect(0, -12, 100, 48), outline(last));
        });
    }

    public void testScrolledListUsesInsetRowEdgesWithoutClippedDivider() throws Throwable {
        runTestOnUiThread(() -> {
            FrameLayout list = new FrameLayout(getInstrumentation().getTargetContext());
            list.layout(0, 0, 124, 100);
            list.setPadding(0, 0, 0, 4);
            Bitmap pixels = Bitmap.createBitmap(124, 100, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(pixels);
            BottomSuggestionStyle style = new BottomSuggestionStyle(-1);
            assertFalse(style.draw(canvas, list, 2));
            row(list, 52, -12, 60);
            row(list, 4, -12, 60);
            row(list, -44, -12, 60);
            assertFalse(style.draw(canvas, list, 0));
            assertTrue(style.draw(canvas, list, 2));
            canvas.drawColor(Color.WHITE);
            assertEquals(Color.TRANSPARENT, pixels.getPixel(12, 0));
            assertEquals(Color.TRANSPARENT, pixels.getPixel(111, 95));
            assertEquals(Color.WHITE, pixels.getPixel(60, 4));
            assertEquals(Color.TRANSPARENT, pixels.getPixel(60, 52));
            assertEquals(Color.TRANSPARENT, pixels.getPixel(60, 98));
        });
    }
}
