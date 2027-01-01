// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.annotation.SuppressLint;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import io.github.chromix.host.HookInstaller;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;

/** Move Chrome's bound action row, leaving the Hub search and overlay in their native parents. */
final class TabHubLayout implements View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
    private static final WeakHashMap<LinearLayout, WeakReference<TabHubLayout>> layouts = new WeakHashMap<>();
    private final LinearLayout toolbar;
    private final BooleanSupplier enabled;
    private ViewTreeObserver pending;
    private Placement placement;

    static void observe(LinearLayout toolbar, BooleanSupplier enabled) {
        WeakReference<TabHubLayout> ref = layouts.get(toolbar);
        TabHubLayout layout = ref == null ? null : ref.get();
        if (layout == null) {
            layout = new TabHubLayout(toolbar, enabled);
            layouts.put(toolbar, new WeakReference<>(layout));
            toolbar.addOnAttachStateChangeListener(layout);
        }
        layout.refresh();
    }

    static void refreshAll() {
        for (WeakReference<TabHubLayout> ref : new ArrayList<>(layouts.values())) {
            TabHubLayout layout = ref.get();
            if (layout != null) layout.refresh();
        }
    }

    private TabHubLayout(LinearLayout toolbar, BooleanSupplier enabled) {
        this.toolbar = toolbar;
        this.enabled = enabled;
    }

    @Override public void onViewAttachedToWindow(View v) { refresh(); }
    @Override public void onViewDetachedFromWindow(View v) {
        cancel();
        if (placement != null) placement.stopTransition();
    }

    private void cancel() {
        if (pending != null && pending.isAlive()) pending.removeOnPreDrawListener(this);
        pending = null;
    }

    private void refresh() {
        if (!toolbar.isAttachedToWindow() || pending != null) return;
        // The coordinator still looks up the action button below hub_toolbar after inflation.
        pending = toolbar.getViewTreeObserver();
        pending.addOnPreDrawListener(this);
        toolbar.invalidate();
    }

    @Override public boolean onPreDraw() {
        cancel();
        try {
            if (!enabled.getAsBoolean()) {
                if (placement == null) return true;
                placement.restore();
                placement = null;
                return false;
            }
            if (placement != null) {
                placement.watchTransition();
                return true;
            }
            placement = resolve(toolbar);
            if (placement == null) return true;
            placement.move();
            return false;
        } catch (RuntimeException failure) {
            HookInstaller.error(failure);
            if (placement != null) {
                placement.restore();
                placement = null;
            }
            return true;
        }
    }

    @SuppressLint("DiscouragedApi") // These IDs belong to Chrome's resource table, not the module.
    static View findHostView(View parent, String name) {
        int id = parent.getResources().getIdentifier(name, "id", parent.getContext().getPackageName());
        return id == 0 ? null : parent.findViewById(id);
    }

    private static Placement resolve(LinearLayout toolbar) {
        if (!(toolbar.getParent() instanceof FrameLayout header)
                || !(header.getParent() instanceof FrameLayout main)
                || findHostView(main, "hub_main_container") != main
                || !(findHostView(main, "hub_pane_host_container") instanceof LinearLayout panes)
                || panes.getParent() != main || panes.getChildCount() != 1
                || !(findHostView(toolbar, "toolbar_action_container") instanceof FrameLayout row)
                || toolbar.indexOfChild(row) != 0 || findHostView(toolbar, "search_box") == null
                || !(findHostView(row, "pane_switcher_card") instanceof FrameLayout tabs)
                || tabs.getParent() != row || findHostView(tabs, "pane_switcher") == null
                || findHostView(row, "menu_button_container") == null) return null;
        View add = findHostView(row, "toolbar_action_button");
        View backdrop = findHostView(header, "search_box_background");
        if (add == null || !(add.getParent() instanceof LinearLayout start)
                || start.getParent() != row || !(panes.getLayoutParams() instanceof FrameLayout.LayoutParams lp)
                || row.getHeight() <= 0 || lp.topMargin != row.getHeight()
                || backdrop == null || !(backdrop.getLayoutParams() instanceof FrameLayout.LayoutParams bg)
                || bg.topMargin != row.getHeight()) return null;
        return new Placement(toolbar, main, panes, backdrop, row, tabs, start, add);
    }

    static final class Placement implements View.OnLayoutChangeListener, ViewTreeObserver.OnPreDrawListener {
        private final LinearLayout toolbar;
        private final FrameLayout main;
        private final View panes, backdrop;
        private final FrameLayout row;
        private final View tabs, start, add;
        private final ViewGroup.LayoutParams originalRow;
        private final FrameLayout.LayoutParams originalPanes, originalBackdrop;
        private final float originalStartX, originalTabsX;
        private final float originalRowY;
        private ColorDrawable surface;
        private ViewTreeObserver observer;
        private ViewGroup container;
        private View browserBar, placeholder;
        private float originalBarY;
        private boolean transitioning;

        Placement(LinearLayout toolbar, FrameLayout main, View panes, View backdrop, FrameLayout row,
                View tabs, View start, View add) {
            this.toolbar = toolbar;
            this.main = main;
            this.panes = panes;
            this.backdrop = backdrop;
            this.row = row;
            this.tabs = tabs;
            this.start = start;
            this.add = add;
            originalRow = row.getLayoutParams();
            originalPanes = (FrameLayout.LayoutParams) panes.getLayoutParams();
            originalBackdrop = (FrameLayout.LayoutParams) backdrop.getLayoutParams();
            originalStartX = start.getTranslationX();
            originalTabsX = tabs.getTranslationX();
            originalRowY = row.getTranslationY();
        }

        void move() {
            // Exchange only the action-row inset. Chrome owns the collapsible search inset.
            FrameLayout.LayoutParams content = new FrameLayout.LayoutParams(originalPanes);
            content.bottomMargin += content.topMargin;
            content.topMargin = 0;
            panes.setLayoutParams(content);
            FrameLayout.LayoutParams bg = new FrameLayout.LayoutParams(originalBackdrop);
            bg.topMargin = 0;
            backdrop.setLayoutParams(bg);
            if (row.getBackground() == null && toolbar.getBackground() instanceof ColorDrawable color) {
                surface = new ColorDrawable(color.getColor() | 0xff000000);
                row.setBackground(surface);
            }
            toolbar.removeView(row);
            main.addView(row, new FrameLayout.LayoutParams(-1, row.getHeight(), Gravity.BOTTOM));
            for (View v : new View[]{row, tabs, start, add}) v.addOnLayoutChangeListener(this);
            align();
            watchTransition();
        }

        void watchTransition() {
            if (observer != null || !main.isAttachedToWindow()
                    || !(main.getParent() instanceof View root)
                    || !(root.getParent() instanceof FrameLayout hub)
                    || !(hub.getParent() instanceof View holder)
                    || !(holder.getParent() instanceof ViewGroup coordinator)
                    || findHostView(holder, "tab_switcher_view_holder") != holder) return;
            View bar = findHostView(coordinator, "bottom_bar_container");
            if (bar == null || bar == row) return;
            bindTransition(hub, bar);
            observer = main.getViewTreeObserver();
            observer.addOnPreDrawListener(this);
        }

        void bindTransition(ViewGroup hub, View bar) {
            container = hub;
            browserBar = bar;
        }

        @Override public boolean onPreDraw() {
            if (container == null) return true;
            if (surface != null && toolbar.getBackground() instanceof ColorDrawable color) {
                int opaque = color.getColor() | 0xff000000;
                if (surface.getColor() != opaque) surface.setColor(opaque);
            }
            if (!browserBar.isShown() || row.getHeight() <= 0 || browserBar.getHeight() != row.getHeight()) {
                resetTransition();
                return true;
            }
            updateTransition();
            return true;
        }

        void updateTransition() {
            if (placeholder != null && placeholder.getParent() != container) resetTransition();
            int count = container.getChildCount();
            if (placeholder == null && count >= 3) {
                View candidate = container.getChildAt(count - 1);
                if (matchesPlaceholder(candidate, row.getHeight())) {
                    placeholder = candidate;
                    placeholder.setAlpha(0f);
                }
            }
            if (placeholder != null) {
                syncProgress(placeholder.getScaleY());
            } else if (count == 2 && toolbar.getAlpha() < 1f
                    && container.getChildAt(1) instanceof ImageView) {
                // EXPAND_NEW_TAB omits the bottom placeholder. The native toolbar fades
                // alongside the expanding thumbnail, but our reparented row no longer does.
                syncProgress(1f - toolbar.getAlpha());
            } else {
                resetTransition();
            }
        }

        // ShrinkExpandHubLayoutAnimatorProvider appends a plain, bottom-pivoted color
        // view above the thumbnail. Chrome owns its scale and removes it on end/cancel.
        static boolean matchesPlaceholder(View view, int height) {
            return view.getClass() == View.class && view.getId() == View.NO_ID
                    && !view.isClickable() && view.getBackground() instanceof ColorDrawable
                    && view.getLayoutParams() instanceof FrameLayout.LayoutParams lp
                    && lp.gravity == Gravity.BOTTOM && lp.width == ViewGroup.LayoutParams.MATCH_PARENT
                    && height > 0 && lp.height == height && lp.bottomMargin == 0
                    && view.getPivotY() == height && view.getAlpha() == 1f;
        }

        private void syncProgress(float scale) {
            if (!transitioning) {
                originalBarY = browserBar.getTranslationY();
                transitioning = true;
            }
            float progress = Math.max(0f, Math.min(1f, scale));
            row.setTranslationY(originalRowY + row.getHeight() * progress);
            browserBar.setTranslationY(originalBarY - browserBar.getHeight() * (1f - progress));
        }

        private void resetTransition() {
            if (!transitioning) return;
            transitioning = false;
            if (placeholder != null) {
                placeholder.setAlpha(1f);
                placeholder = null;
            }
            row.setTranslationY(originalRowY);
            browserBar.setTranslationY(originalBarY);
        }

        void stopTransition() {
            if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
            observer = null;
            resetTransition();
            container = null;
            browserBar = null;
        }

        @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                int oldL, int oldT, int oldR, int oldB) {
            align();
        }

        private void align() {
            // Translate the whole native button parent so hit testing includes its new position.
            int center = row.getWidth() / 2;
            int edge = center - (add.getWidth() + 1) / 2 - tabs.getWidth();
            if (edge < 0) {
                // On very narrow windows keep Chrome's original horizontal layout, still at the bottom.
                resetOffsets();
                return;
            }
            int inset = Math.min(edge, NativeUi.dp(row.getContext(), 12));
            boolean rtl = row.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            int left = rtl ? row.getWidth() - inset - tabs.getWidth() : inset;
            tabs.setTranslationX(left - tabs.getLeft());
            start.setTranslationX(center - start.getLeft() - add.getLeft() - add.getWidth() / 2f);
        }

        private void resetOffsets() {
            start.setTranslationX(originalStartX);
            tabs.setTranslationX(originalTabsX);
        }

        void restore() {
            for (View v : new View[]{row, tabs, start, add}) v.removeOnLayoutChangeListener(this);
            resetOffsets();
            stopTransition();
            if (surface != null && row.getBackground() == surface) row.setBackground(null);
            surface = null;
            if (row.getParent() == main) main.removeView(row);
            if (row.getParent() == null) toolbar.addView(row, 0, originalRow);
            panes.setLayoutParams(originalPanes);
            backdrop.setLayoutParams(originalBackdrop);
        }
    }
}
