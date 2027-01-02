// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager.LayoutParams;

/** Window policy for full-screen dialogs. Floating dialogs keep their own bounds and dimming. */
final class EdgeToEdgeDialog {
    private EdgeToEdgeDialog() {}

    static boolean showPage(Activity activity, Dialog dialog, View root) {
        Rect safe = new Rect();
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            readInsets(insets, safe);
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        // An opaque settings page owns both bar backgrounds, even over a differently themed tab.
        return show(activity, dialog, root, false);
    }

    static boolean showSheet(Activity activity, Dialog dialog, View root) {
        return show(activity, dialog, root, true);
    }

    private static boolean show(Activity activity, Dialog dialog, View root, boolean sheet) {
        Window window = dialog.getWindow();
        if (window == null) return false;
        dialog.setContentView(root);
        // Installing the decor applies the theme's window animation. Only the sheet's
        // card and scrim should animate, without a second fade over the host toolbar.
        if (sheet) {
            window.setWindowAnimations(0);
            window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        }
        Window hostWindow = sheet ? activity.getWindow() : null;
        configureWindow(window);
        Context ctx = root.getContext();
        syncSystemBarsAppearance(hostWindow, window, ctx);
        if (!NativeUi.showDialog(activity, dialog)) return false;
        syncSystemBarsAppearance(hostWindow, window, ctx);
        root.requestApplyInsets();
        return true;
    }

    static void readInsets(WindowInsets insets, Rect safe) {
        if (Build.VERSION.SDK_INT >= 30) {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            safe.set(bars.left, bars.top, bars.right, bars.bottom);
            return;
        }
        safe.set(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
        DisplayCutout cutout = insets.getDisplayCutout();
        if (cutout != null) {
            safe.left = Math.max(safe.left, cutout.getSafeInsetLeft());
            safe.top = Math.max(safe.top, cutout.getSafeInsetTop());
            safe.right = Math.max(safe.right, cutout.getSafeInsetRight());
            safe.bottom = Math.max(safe.bottom, cutout.getSafeInsetBottom());
        }
    }

    private static void configureWindow(Window window) {
        window.setFormat(PixelFormat.TRANSLUCENT);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.clearFlags(LayoutParams.FLAG_DIM_BEHIND);
        window.addFlags(LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
        window.setElevation(0f);
        if (Build.VERSION.SDK_INT >= 31) {
            window.setBackgroundBlurRadius(0);
            window.clearFlags(LayoutParams.FLAG_BLUR_BEHIND);
        }
        window.setSoftInputMode(LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        window.addFlags(LayoutParams.FLAG_LAYOUT_IN_SCREEN);
        LayoutParams attrs = window.getAttributes();
        attrs.width = attrs.height = LayoutParams.MATCH_PARENT;
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            // Floating windows can still end above the gesture bar even with decor fitting off.
            attrs.setFitInsetsTypes(0);
            attrs.layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        } else {
            attrs.layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        window.setAttributes(attrs);
        View dlgDecor = window.getDecorView();
        dlgDecor.setBackgroundColor(Color.TRANSPARENT);
        dlgDecor.setPadding(0, 0, 0, 0);
        View contentRoot = window.findViewById(android.R.id.content);
        if (contentRoot != null) contentRoot.setBackground(null);
    }

    private static void syncSystemBarsAppearance(Window hostWindow, Window dialogWindow, Context ctx) {
        boolean darkSheet = NativeUi.dark(ctx);
        if (Build.VERSION.SDK_INT >= 30) {
            int statusFlag = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
            int navFlag = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            int mask = statusFlag | navFlag;
            WindowInsetsController hostCtrl = hostWindow == null ? null : hostWindow.getInsetsController();
            int appearance;
            if (hostCtrl != null) {
                int hostStatus = hostCtrl.getSystemBarsAppearance() & statusFlag;
                int sheetNav = darkSheet ? 0 : navFlag;
                appearance = hostStatus | sheetNav;
            } else {
                appearance = darkSheet ? 0 : mask;
            }
            WindowInsetsController dialogCtrl = dialogWindow.getInsetsController();
            if (dialogCtrl != null) dialogCtrl.setSystemBarsAppearance(appearance, mask);
        } else {
            @SuppressWarnings("deprecation")
            int statusFlag = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            @SuppressWarnings("deprecation")
            int navFlag = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            @SuppressWarnings("deprecation")
            int mask = statusFlag | navFlag;
            @SuppressWarnings("deprecation")
            int flags;
            if (hostWindow != null && hostWindow.peekDecorView() != null) {
                @SuppressWarnings("deprecation")
                int hostStatus = hostWindow.peekDecorView().getSystemUiVisibility() & statusFlag;
                int sheetNav = darkSheet ? 0 : navFlag;
                flags = hostStatus | sheetNav;
            } else {
                flags = darkSheet ? 0 : mask;
            }
            View dlgDecor = dialogWindow.getDecorView();
            @SuppressWarnings("deprecation")
            int current = dlgDecor.getSystemUiVisibility();
            @SuppressWarnings("deprecation")
            int updated = (current & ~mask) | flags;
            dlgDecor.setSystemUiVisibility(updated);
        }
    }

    static void syncSheetNavigationBar(Dialog dialog, boolean darkSheet) {
        if (dialog == null || dialog.getWindow() == null) return;
        Window window = dialog.getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctrl = window.getInsetsController();
            if (ctrl != null) {
                int navFlag = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(darkSheet ? 0 : navFlag, navFlag);
            }
        } else {
            View decor = window.getDecorView();
            @SuppressWarnings("deprecation")
            int navFlag = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            @SuppressWarnings("deprecation")
            int current = decor.getSystemUiVisibility();
            @SuppressWarnings("deprecation")
            int updated = darkSheet ? (current & ~navFlag) : (current | navFlag);
            decor.setSystemUiVisibility(updated);
        }
    }
}
