// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.test.InstrumentationTestCase;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

public final class BottomSheetDeviceTest extends InstrumentationTestCase {
    public void testPageSheetCoversBarsAndKeepsControlsSafe() throws Throwable {
        runTestOnUiThread(() -> {
            Context context = NativeUi.settingsContext(getInstrumentation().getTargetContext());
            // Exercise real window attributes and views without launching an Activity from the background.
            Window host = new Dialog(context).getWindow();
            host.getDecorView();
            Activity owner = new Activity() {
                @Override public Window getWindow() { return host; }
            };
            Dialog dialog = testDialog(context);
            ScriptPanelLayout card = new ScriptPanelLayout(dialog.getContext());
            if (Build.VERSION.SDK_INT >= 30) {
                host.getInsetsController().setSystemBarsAppearance(
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
            assertTrue(card.show(owner, dialog));
            Window window = dialog.getWindow();
            var attrs = window.getAttributes();
            assertEquals("Sheet must not fade over the host toolbar", 0, attrs.windowAnimations);
            assertEquals(0, attrs.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, attrs.height);
            assertEquals(Color.TRANSPARENT, window.getStatusBarColor());
            assertEquals(Color.TRANSPARENT, window.getNavigationBarColor());
            if (Build.VERSION.SDK_INT >= 29) {
                assertFalse(window.isStatusBarContrastEnforced());
                assertFalse(window.isNavigationBarContrastEnforced());
            }
            if (Build.VERSION.SDK_INT >= 30) {
                assertEquals(0, attrs.getFitInsetsTypes());
                int statusFlag = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
                int navFlag = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                assertEquals(host.getInsetsController().getSystemBarsAppearance() & statusFlag,
                        window.getInsetsController().getSystemBarsAppearance() & statusFlag);
                assertEquals(NativeUi.dark(context) ? 0 : navFlag,
                        window.getInsetsController().getSystemBarsAppearance() & navFlag);
                assertEquals(NativeUi.dp(context, UiMetrics.CONTROL_HEIGHT),
                        card.getChildAt(0).getLayoutParams().height);
                ViewGroup root = (ViewGroup) card.getParent();
                for (int keyboard : new int[]{0, 360, 360, 0}) {
                    WindowInsets insets = new WindowInsets.Builder()
                            .setInsets(WindowInsets.Type.systemBars(), Insets.of(8, 60, 12, 52))
                            .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, keyboard))
                            .build();
                    root.dispatchApplyWindowInsets(insets);
                    assertEquals(Math.max(52, keyboard), card.getPaddingBottom());
                    var lp = (ViewGroup.MarginLayoutParams) card.getLayoutParams();
                    assertEquals(60, lp.topMargin);
                    int narrow = NativeUi.dp(context, 320);
                    layoutSheet(root, narrow);
                    assertEquals(8, card.getLeft());
                    assertEquals(narrow - 12, card.getRight());
                    assertEquals(0, lp.bottomMargin);
                }
                int limit = NativeUi.dp(context, UiMetrics.SHEET_MAX_WIDTH);
                for (int left : new int[]{80, 0}) {
                    root.dispatchApplyWindowInsets(new WindowInsets.Builder()
                            .setInsets(WindowInsets.Type.systemBars(), Insets.of(left, 60, 80 - left, 52))
                            .build());
                    layoutSheet(root, limit + 280);
                    assertEquals(limit, card.getWidth());
                    assertEquals(left + 100, card.getLeft());
                    assertEquals(100 + 80 - left, root.getWidth() - card.getRight());
                }
            }
            assertTrue(card.getChildAt(0).performClick());
            assertFalse(dialog.isShowing());
        });
    }

    private static void layoutSheet(View root, int width) {
        int height = NativeUi.dp(root.getContext(), 640);
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
    }

    public void testIncognitoSheetUsesLightNavBarIconsOverLightHost() throws Throwable {
        runTestOnUiThread(() -> {
            Context base = new ContextThemeWrapper(getInstrumentation().getTargetContext(),
                    android.R.style.Theme_Material_Light_NoActionBar);
            Window host = new Dialog(base).getWindow();
            host.getDecorView();
            Activity owner = new Activity() {
                @Override public Window getWindow() { return host; }
            };
            Context inc = NativeUi.incognitoSettingsContext(base);
            Dialog dialog = testDialog(inc);
            ScriptPanelLayout card = new ScriptPanelLayout(inc);
            if (Build.VERSION.SDK_INT >= 30) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                host.getInsetsController().setSystemBarsAppearance(mask, mask);
            }
            assertTrue(card.show(owner, dialog));
            if (Build.VERSION.SDK_INT >= 30) {
                int statusFlag = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
                int navFlag = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                WindowInsetsController ctrl = dialog.getWindow().getInsetsController();
                assertEquals(statusFlag, ctrl.getSystemBarsAppearance() & statusFlag);
                assertEquals(0, ctrl.getSystemBarsAppearance() & navFlag);
                EdgeToEdgeDialog.syncSheetNavigationBar(dialog, false);
                assertEquals(statusFlag, ctrl.getSystemBarsAppearance() & statusFlag);
                assertEquals(navFlag, ctrl.getSystemBarsAppearance() & navFlag);
                EdgeToEdgeDialog.syncSheetNavigationBar(dialog, true);
                assertEquals(statusFlag, ctrl.getSystemBarsAppearance() & statusFlag);
                assertEquals(0, ctrl.getSystemBarsAppearance() & navFlag);
            }
            dialog.dismiss();
        });
    }

    public void testSettingsPageUsesOwnThemeAndAvoidsKeyboard() throws Throwable {
        runTestOnUiThread(() -> {
            Context base = getInstrumentation().getTargetContext();
            for (boolean dark : new boolean[]{false, true}) {
                Context context = new ContextThemeWrapper(base, dark ? android.R.style.Theme_Material_NoActionBar
                        : android.R.style.Theme_Material_Light_NoActionBar);
                Dialog dialog = testDialog(context);
                View page = new View(context);
                assertTrue(EdgeToEdgeDialog.showPage(new Activity(), dialog, page));
                Window window = dialog.getWindow();
                assertEquals(Color.TRANSPARENT, window.getStatusBarColor());
                assertEquals(Color.TRANSPARENT, window.getNavigationBarColor());
                assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, window.getAttributes().height);
                if (Build.VERSION.SDK_INT >= 30) {
                    assertEquals(0, window.getAttributes().getFitInsetsTypes());
                    int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    assertEquals(dark ? 0 : mask, window.getInsetsController().getSystemBarsAppearance() & mask);
                    for (int ime : new int[]{0, 420, 420, 0}) {
                        page.dispatchApplyWindowInsets(new WindowInsets.Builder()
                                .setInsets(WindowInsets.Type.systemBars(), Insets.of(0, 60, 0, 52))
                                .setInsets(WindowInsets.Type.displayCutout(), Insets.of(24, 0, 0, 0))
                                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, ime))
                                .build());
                        assertEquals(24, page.getPaddingLeft());
                        assertEquals(60, page.getPaddingTop());
                        assertEquals(Math.max(52, ime), page.getPaddingBottom());
                    }
                }
                dialog.dismiss();
            }
        });
    }

    public void testCenteredDialogKeepsFloatingWindow() throws Throwable {
        runTestOnUiThread(() -> {
            Context context = NativeUi.settingsContext(getInstrumentation().getTargetContext());
            Window host = new Dialog(context).getWindow();
            int width = NativeUi.dp(context, 320);
            host.getDecorView().layout(0, 0, width, NativeUi.dp(context, 640));
            Activity owner = new Activity() {
                @Override public Window getWindow() { return host; }
            };
            Dialog dialog = testDialog(context);
            assertTrue(NativeUi.presentDialog(owner, dialog, new View(context), NativeUi.DIALOG_COMPACT));
            var attrs = dialog.getWindow().getAttributes();
            assertEquals(Gravity.CENTER, attrs.gravity);
            assertTrue((attrs.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0);
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, attrs.height);
            assertEquals(NativeUi.dp(context, 280), attrs.width);
            dialog.dismiss();
        });
    }

    public void testFallbackBackDoesNotPopTwiceAfterSystemCallback() {
        int[] pops = {0};
        Runnable back = () -> pops[0]++;
        int key = KeyEvent.KEYCODE_BACK;
        KeyEvent up = new KeyEvent(KeyEvent.ACTION_UP, key);
        KeyEvent canceled = KeyEvent.changeFlags(up, KeyEvent.FLAG_CANCELED);
        assertFalse(ChromeSettingsPages.handleFallbackKey(key, new KeyEvent(KeyEvent.ACTION_DOWN, key), back));
        back.run();
        assertTrue(ChromeSettingsPages.handleFallbackKey(key, canceled, back));
        assertEquals(1, pops[0]);
        assertTrue(ChromeSettingsPages.handleFallbackKey(key, up, back));
        assertEquals(2, pops[0]);
    }

    private static Dialog testDialog(Context context) {
        Dialog dialog = new Dialog(context) {
            private boolean showing;
            @Override public void show() { showing = true; }
            @Override public void dismiss() { showing = false; }
            @Override public boolean isShowing() { return showing; }
        };
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        return dialog;
    }
}
