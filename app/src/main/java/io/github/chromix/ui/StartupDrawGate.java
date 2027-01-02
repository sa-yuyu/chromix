// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.chromix.R;

import java.util.IdentityHashMap;
import java.util.function.LongSupplier;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static io.github.chromix.ui.NativeUi.dp;

/** Main thread only. Cover the window without cancelling Chrome's first draw. */
final class StartupDrawGate implements Runnable {
    private final Handler main;
    private final LongSupplier deadline;
    private final IdentityHashMap<FrameLayout, Screen> screens = new IdentityHashMap<>();
    private Runnable removeHook;

    StartupDrawGate(Handler main, LongSupplier deadline) {
        this.main = main;
        this.deadline = deadline;
    }

    void watch(View decor) {
        long until = deadline.getAsLong();
        if (!(decor instanceof FrameLayout root) || until <= SystemClock.uptimeMillis()
                || screens.containsKey(root)) return;
        Screen screen = new Screen(root.getContext());
        if (screens.isEmpty() && !main.postAtTime(this, until)) return;
        screens.put(root, screen);
        root.addView(screen, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        View content = root.findViewById(android.R.id.content);
        if (content != null) {
            screen.content = content;
            screen.previous = content.getImportantForAccessibility();
            content.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
    }

    void enableFirstFrame() {
        if (screens.isEmpty() || removeHook != null) return;
        removeHook = StartupFrame.install(this);
    }

    // Chrome may cancel drawing until the active tab exists. Allow just the
    // initial covered frame. Later frames retain every host listener's decision.
    boolean coveredFirstFrame(ViewTreeObserver tree) {
        if (deadline.getAsLong() <= SystemClock.uptimeMillis()) return false;
        for (var entry : screens.entrySet()) {
            FrameLayout root = entry.getKey();
            Screen screen = entry.getValue();
            if (root.getViewTreeObserver() != tree || !screen.isShown() || !screen.claimFirstFrame(root)) continue;
            main.post(this::removeIfDrawn);
            return true;
        }
        return false;
    }

    private void removeIfDrawn() {
        if (removeHook == null) return;
        for (Screen screen : screens.values()) if (!screen.drawn) return;
        removeHook.run();
        removeHook = null;
    }

    void release(View decor) {
        Screen screen = screens.remove(decor);
        if (screen == null) return;
        if (screens.isEmpty()) main.removeCallbacks(this);
        removeIfDrawn();
        View content = screen.content;
        if (content != null
                && content.getImportantForAccessibility() == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            content.setImportantForAccessibility(screen.previous);
        ((FrameLayout) decor).removeView(screen);
    }

    @Override public void run() {
        for (View root : screens.keySet().toArray(new View[0])) release(root);
    }

    static final class Screen extends LinearLayout {
        View content;
        int previous;
        private boolean drawn;

        boolean claimFirstFrame(FrameLayout root) {
            if (drawn || !isOpaque() || getParent() != root
                    || getLeft() != 0 || getTop() != 0 || getAlpha() != 1f
                    || !getMatrix().isIdentity() || getClipBounds() != null || getAnimation() != null
                    || root.getScrollX() != 0 || root.getScrollY() != 0
                    || getWidth() == 0 || getWidth() != root.getWidth()
                    || getHeight() == 0 || getHeight() != root.getHeight()) return false;
            int index = root.indexOfChild(this);
            if (index < 0) return false;
            // Allow system-bar background views appended by DecorView.updateColorViews().
            // Reject any other view above us or any elevated sibling.
            for (int i = 0; i < root.getChildCount(); i++) {
                if (i == index) continue;
                View sibling = root.getChildAt(i);
                if (i > index) {
                    int id = sibling.getId();
                    if (id != android.R.id.statusBarBackground
                            && id != android.R.id.navigationBarBackground) return false;
                }
                if (sibling.getVisibility() == VISIBLE && sibling.getZ() > getZ()) return false;
            }
            drawn = true;
            return true;
        }

        Screen(Context host) {
            super(NativeUi.settingsContext(host));
            Context context = getContext();
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setBackgroundColor(NativeUi.panelSurface(context));
            int margin = dp(context, UiMetrics.DIALOG_PADDING);
            setPadding(margin, 0, margin, 0);
            setClickable(true);
            setElevation(dp(context, 24));
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            ImageView logo = new ImageView(context);
            logo.setImageDrawable(ModuleStrings.forHost(host).getDrawable(R.mipmap.ic_launcher, null));
            logo.setBackground(NativeUi.shape(context, NativeUi.panelSurface(context), UiMetrics.GROUP_RADIUS));
            logo.setClipToOutline(true);
            logo.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            int size = dp(context, 80);
            addView(logo, size, size);

            TextView status = new TextView(context);
            status.setText(ModuleStrings.string(host, R.string.startup_preparing));
            status.setTextColor(NativeUi.color(context, android.R.attr.textColorPrimary));
            status.setTextSize(UiMetrics.INPUT);
            status.setGravity(Gravity.CENTER);
            status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            status.setPadding(0, margin, 0, dp(context, UiMetrics.ROW_VERTICAL));
            addView(status, WRAP_CONTENT, WRAP_CONTENT);
        }
    }
}
