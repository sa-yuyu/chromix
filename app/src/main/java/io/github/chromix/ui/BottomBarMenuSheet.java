// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import io.github.chromix.R;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HostReflection;
import io.github.chromix.script.BottomToolbarConfig;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Two-row swipeable menu covering the browser toolbar. */
final class BottomBarMenuSheet {
    private static final String ICON_ROW_KEY = "icon_row_menu_id";
    private static final int SCRIM_COLOR = Color.argb(0x66, 0, 0, 0);

    private static WeakReference<Dialog> activeDialog;
    private static WeakReference<Activity> activeActivity;

    private record MenuEntry(
            int itemId,
            String stableKey,
            String title,
            Drawable icon,
            boolean enabled,
            boolean checkable,
            boolean checked,
            boolean showBadge,
            boolean iconNoTint,
            Object model) {}

    private BottomBarMenuSheet() {}

    static boolean isShowing(Activity activity) {
        if (activity == null || activeDialog == null || activeActivity == null) return false;
        Dialog dialog = activeDialog.get();
        Activity owner = activeActivity.get();
        return dialog != null && dialog.isShowing() && owner == activity;
    }

    static void dismissActive() {
        Dialog dialog = activeDialog == null ? null : activeDialog.get();
        activeDialog = null;
        activeActivity = null;
        if (dialog != null && dialog.isShowing()) {
            try { dialog.dismiss(); } catch (Throwable ignored) {}
        }
    }

    static void dismissIfActivity(Activity activity) {
        if (activity == null) return;
        Activity owner = activeActivity == null ? null : activeActivity.get();
        if (owner == activity) dismissActive();
    }

    static void show(Activity activity, NativeScriptUi ui, LinearLayout bar) {
        if (ui.alive(activity) && !tryShow(activity, ui, bar)) {
            Toast.makeText(activity, ModuleStrings.string(activity, R.string.unavailable), Toast.LENGTH_SHORT).show();
        }
    }

    static boolean tryShow(Activity activity, NativeScriptUi ui, LinearLayout bar) {
        if (!ui.alive(activity)) return false;
        if (isShowing(activity)) {
            dismissActive();
            return true;
        }
        dismissActive();

        Object delegate = ChromeBottomBarHooks.menuDelegate(activity);
        if (delegate == null) return false;

        List<MenuEntry> liveEntries;
        boolean incognito = false;
        try {
            Object activeTab = ChromeHost.activeTab(activity);
            incognito = activeTab != null && Boolean.TRUE.equals(HostReflection.callMethod(activeTab, "isIncognito"));
            liveEntries = readLiveEntries(activity, delegate);
        } catch (Throwable failure) {
            Log.i(ChromixPolicy.LOG_TAG, "US_BOTTOM_MENU_FAILED type=" + failure.getClass().getName());
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (frame.getClassName().startsWith("io.github.chromix")) {
                    Log.i(ChromixPolicy.LOG_TAG, "US_BOTTOM_MENU_AT " + frame);
                    break;
                }
            }
            return false;
        }

        if (!incognito && !liveEntries.isEmpty()) {
            Map<String, String> catalog = new LinkedHashMap<>();
            for (MenuEntry entry : liveEntries) {
                if (!entry.stableKey().isEmpty() && !entry.title().isEmpty()) {
                    catalog.putIfAbsent(entry.stableKey(), entry.title());
                }
            }
            try { ui.store.updateBottomMenuCatalog(catalog, false); } catch (Exception ignored) {}
        }

        Map<String, String> catalogTitles = new LinkedHashMap<>();
        for (BottomToolbarConfig.CatalogEntry entry : ui.store.bottomMenuCatalog()) {
            catalogTitles.putIfAbsent(entry.key(), entry.title());
        }

        Context ctx = NativeUi.settingsContext(activity);
        Dialog dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle(ModuleStrings.forHost(activity).getString(R.string.bottom_bar_action_menu));
        dialog.setCanceledOnTouchOutside(true);

        int panelWidth = activity.getWindow().getDecorView().getWidth();
        if (panelWidth <= 0) panelWidth = ctx.getResources().getDisplayMetrics().widthPixels;

        FrameLayout root = new FrameLayout(ctx);
        root.setClipChildren(true);

        View scrim = new View(ctx);
        scrim.setBackgroundColor(SCRIM_COLOR);
        scrim.setClickable(true);
        scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        scrim.setOnClickListener(v -> dialog.dismiss());
        root.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(NativeUi.shape(ctx, NativeUi.panelSurface(ctx), 24));
        card.setClipToOutline(true);
        card.setClickable(true);

        FrameLayout dragHandle = new FrameLayout(ctx);
        View handle = new View(ctx);
        int handleColor = NativeUi.color(ctx, android.R.attr.textColorSecondary);
        handle.setBackground(NativeUi.shape(ctx, (handleColor & 0xffffff) | 0x66000000, 2));
        handle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams handleLp = new FrameLayout.LayoutParams(
                NativeUi.dp(ctx, 32), NativeUi.dp(ctx, 4), Gravity.CENTER);
        dragHandle.addView(handle, handleLp);
        dragHandle.setContentDescription(ModuleStrings.string(ctx, R.string.drag_down_to_close));
        dragHandle.setOnClickListener(v -> dialog.dismiss());
        attachDragDismiss(ctx, dragHandle, card, dialog);
        card.addView(dragHandle, new LinearLayout.LayoutParams(-1, handleLp.height + NativeUi.dp(ctx, 20)));

        // Only the grid scrolls on short windows. The two actions stay above system navigation.
        ScrollView content = new ScrollView(ctx);
        content.setVerticalScrollBarEnabled(false);
        HorizontalSnapPager pager = buildMenuGrid(activity, ctx, ui, dialog, delegate, liveEntries,
                catalogTitles, panelWidth);
        content.addView(pager, new ScrollView.LayoutParams(-1, -2));
        card.addView(content, new LinearLayout.LayoutParams(-1, -2, 1f));
        card.addView(buildActions(ctx, ui.material, pager, bar, dialog::dismiss, () -> {
            if (ui.alive(activity)) activity.finishAndRemoveTask();
        }), new LinearLayout.LayoutParams(-1, -2));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(card, cardLp);
        // A floating dialog may already exclude the navigation bar. Compare both windows
        // in screen coordinates, without including the card's animated translation.
        int[] location = new int[2];
        card.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (bar == null || !bar.isShown() || bar.getHeight() == 0) return;
            root.getLocationOnScreen(location);
            int rootY = location[1];
            bar.getLocationOnScreen(location);
            int target = location[1] - rootY + bar.getHeight();
            int safeBottom = root.getHeight() - root.getPaddingBottom();
            if (target >= view.getHeight() + root.getPaddingTop() && target <= safeBottom) {
                view.offsetTopAndBottom(target - b);
            }
        });
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });

        dialog.setContentView(root);

        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setElevation(0f);
            if (Build.VERSION.SDK_INT >= 31) {
                window.setBackgroundBlurRadius(0);
                window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            }
            if (Build.VERSION.SDK_INT >= 30) {
                window.setDecorFitsSystemWindows(false);
            }
            window.setWindowAnimations(0);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
            window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        }

        dialog.setOnDismissListener(ignored -> {
            card.removeAllViews();
            if (activeDialog != null && activeDialog.get() == dialog) {
                activeDialog = null;
                activeActivity = null;
            }
            if (ChromeHostResolver.has("app_menu_delegate_dismiss")) {
                try {
                    ChromeHostResolver.call("app_menu_delegate_dismiss", delegate);
                } catch (Throwable ignored2) {}
            }
        });

        activeDialog = new WeakReference<>(dialog);
        activeActivity = new WeakReference<>(activity);
        if (!NativeUi.showDialog(activity, dialog)) {
            activeDialog = null;
            activeActivity = null;
            return false;
        }
        if (window != null) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            window.setAttributes(lp);
        }
        root.requestApplyInsets();

        if (ValueAnimator.areAnimatorsEnabled()) {
            scrim.setAlpha(0f);
            scrim.animate().alpha(1f).setDuration(140).start();
            card.setAlpha(0.85f);
            card.setTranslationY(NativeUi.dp(ctx, 24));
            card.animate().alpha(1f).translationY(0f)
                    .setDuration(160).setInterpolator(new DecelerateInterpolator()).start();
        }
        return true;
    }

    static FrameLayout buildActions(Context ctx, NativeUi material, HorizontalSnapPager pager,
            LinearLayout bar, Runnable dismiss, Runnable exit) {
        FrameLayout actions = new ToolbarActions(ctx, bar);
        if (pager.pageCount > 1) actions.addView(new PageIndicator(ctx, pager));
        addAction(actions, material, R.drawable.ic_bottom_menu_exit, R.string.bottom_menu_exit_browser, () -> {
            dismiss.run();
            exit.run();
        });
        addAction(actions, material, R.drawable.ic_bottom_menu_close, R.string.bottom_menu_close, dismiss);
        return actions;
    }

    static FrameLayout tabActions(Context ctx, LinearLayout bar) {
        return new ToolbarActions(ctx, bar, 0, 2, 4);
    }

    /** Align controls with Chrome's slots. Without explicit indices, use the trailing slots. */
    private static final class ToolbarActions extends FrameLayout {
        private final int[] slots;
        private final LinearLayout bar;
        private final int[] location = new int[2];
        private final int[] starts = new int[BottomToolbarConfig.SLOT_COUNT];
        private boolean measuredSlots;

        ToolbarActions(Context ctx, LinearLayout bar, int... slots) {
            super(ctx);
            this.bar = bar;
            this.slots = slots;
            setMinimumHeight(NativeUi.dp(ctx, 48));
        }

        private boolean hasFiveSlots() {
            if (bar == null || bar.getWidth() == 0 || bar.getChildCount() < BottomToolbarConfig.SLOT_COUNT) return false;
            for (int i = 0; i < BottomToolbarConfig.SLOT_COUNT; i++) {
                View slot = bar.getChildAt(i);
                if (slot.getVisibility() != VISIBLE || slot.getWidth() == 0) return false;
            }
            return true;
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int height = resolveSize(Math.max(getMinimumHeight(), bar == null ? 0 : bar.getHeight()), heightSpec);
            setMeasuredDimension(width, height);
            measuredSlots = hasFiveSlots();
            int count = BottomToolbarConfig.SLOT_COUNT;
            for (int i = 0; i < getChildCount(); i++) {
                int slotIndex = slots.length == 0 ? count - getChildCount() + i : slots[i];
                int slotWidth;
                if (measuredSlots) {
                    View slot = bar.getChildAt(slotIndex);
                    starts[i] = slot.getLeft();
                    slotWidth = slot.getWidth();
                } else {
                    // The bottom address bar has no slots. Also use equal widths before layout.
                    int column = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? count - 1 - slotIndex : slotIndex;
                    starts[i] = width * column / count;
                    slotWidth = width * (column + 1) / count - starts[i];
                }
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(slotWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
            }
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int offset = 0;
            if (measuredSlots && bar.isAttachedToWindow()) {
                getLocationOnScreen(location);
                int origin = location[0];
                bar.getLocationOnScreen(location);
                offset = location[0] - origin;
            }
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                int x = offset + starts[i];
                child.layout(x, 0, x + child.getMeasuredWidth(), child.getMeasuredHeight());
            }
        }
    }

    private static int menuColumns(Context ctx, int width) {
        float widthDp = width / ctx.getResources().getDisplayMetrics().density;
        return BottomToolbarConfig.gridColumns(widthDp, ctx.getResources().getConfiguration().fontScale);
    }

    private static void addAction(FrameLayout actions, NativeUi material, int iconRes, int label, Runnable action) {
        Context ctx = actions.getContext();
        Button button = material.iconButton(ctx);
        String title = ModuleStrings.string(ctx, label);
        button.setContentDescription(title);
        button.setTooltipText(title);
        Drawable icon = ModuleStrings.forHost(ctx).getDrawable(iconRes, null).mutate();
        icon.setTint(NativeUi.color(ctx, android.R.attr.textColorPrimary));
        button.setForegroundGravity(Gravity.CENTER);
        button.setForeground(icon);
        button.setOnClickListener(v -> action.run());
        actions.addView(button);
    }

    private static HorizontalSnapPager buildMenuGrid(Activity activity, Context ctx, NativeScriptUi ui, Dialog dialog,
            Object delegate, List<MenuEntry> liveEntries, Map<String, String> catalogTitles,
            int panelWidth) {
        BottomToolbarConfig config = ui.store.bottomToolbarConfig();
        List<MenuEntry> merged = BottomToolbarConfig.mergeMenuItemsWithPlaceholders(
                liveEntries, MenuEntry::stableKey, config.menuOrder(), config.menuHidden(),
                key -> buildPlaceholder(activity, ctx, key, catalogTitles));

        List<View> tiles = new ArrayList<>(merged.size() + 1);
        for (MenuEntry entry : merged) {
            tiles.add(buildTile(ctx, entry, () -> {
                dialog.dismiss();
                dispatchMenuClick(activity, delegate, entry.model(), entry.itemId(), ui);
            }));
        }
        return buildGrid(ctx, panelWidth, tiles, route -> {
            dialog.dismiss();
            if (ui.alive(activity)) ui.pages.openFromPanel(activity, route);
        });
    }

    static HorizontalSnapPager buildGrid(Context ctx, int panelWidth, List<View> menuTiles, Consumer<String> openPage) {
        // Keep the editor reachable even when every configurable action is hidden.
        List<View> tiles = new ArrayList<>(menuTiles);
        MenuEntry edit = new MenuEntry(0, "", ModuleStrings.string(ctx, R.string.bottom_menu_customize_order),
                new ChromeUiIcon(ctx, Icon.SORT, 24), true, false, false, false, false, null);
        View customize = buildTile(ctx, edit, () -> openPage.accept(BottomBarSettingsPage.MENU_ORDER_ROUTE));
        customize.setContentDescription(ModuleStrings.string(ctx, R.string.bottom_menu_edit_order));
        tiles.add(customize);

        int cols = menuColumns(ctx, panelWidth);
        List<List<View>> pages = BottomToolbarConfig.paginate(tiles, cols);
        HorizontalSnapPager pager = new HorizontalSnapPager(ctx, pages.size());
        for (List<View> page : pages) {
            pager.pagesRow.addView(buildPageGrid(ctx, page, cols, pages.size() > 1));
        }
        return pager;
    }

    private static MenuEntry buildPlaceholder(Activity activity, Context ctx, String canonKey,
            Map<String, String> catalogTitles) {
        if (!BottomToolbarConfig.DEFAULT_MENU_KEY_SET.contains(canonKey)) return null;
        String title = catalogTitles.get(canonKey);
        if (title == null || title.isEmpty()) {
            int res = BottomBarSettingsPage.fallbackMenuLabelRes(canonKey);
            title = res != 0 ? ModuleStrings.string(ctx, res) : canonKey;
        }
        Drawable icon = new ChromeUiIcon(activity, BottomBarSettingsPage.fallbackMenuIcon(canonKey), 24);
        return new MenuEntry(0, canonKey, title, icon, false, false, false, false, false, null);
    }

    private static View buildPageGrid(Context ctx, List<View> items, int cols, boolean padSecondRow) {
        LinearLayout page = new LinearLayout(ctx);
        page.setOrientation(LinearLayout.VERTICAL);
        for (int rowIdx = 0; rowIdx < 2; rowIdx++) {
            int start = rowIdx * cols;
            if (start >= items.size()) {
                if (rowIdx == 1 && padSecondRow) {
                    View spacer = new View(ctx);
                    spacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    LinearLayout.LayoutParams spacerLp = new LinearLayout.LayoutParams(-1, NativeUi.dp(ctx, 76));
                    spacerLp.topMargin = NativeUi.dp(ctx, 8);
                    page.addView(spacer, spacerLp);
                }
                break;
            }
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (rowIdx > 0) rowLp.topMargin = NativeUi.dp(ctx, 8);
            for (int col = 0; col < cols; col++) {
                int idx = start + col;
                if (idx < items.size()) {
                    row.addView(items.get(idx),
                            new LinearLayout.LayoutParams(0, -2, 1f));
                } else {
                    View empty = new View(ctx);
                    empty.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    row.addView(empty, new LinearLayout.LayoutParams(0, NativeUi.dp(ctx, 72), 1f));
                }
            }
            page.addView(row, rowLp);
        }
        return page;
    }

    private static View buildTile(Context ctx, MenuEntry entry, Runnable action) {
        LinearLayout tile = new LinearLayout(ctx);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        int padH = NativeUi.dp(ctx, 2);
        int padV = NativeUi.dp(ctx, 8);
        tile.setPadding(padH, padV, padH, padV);
        tile.setMinimumHeight(NativeUi.dp(ctx, 72));
        tile.setMinimumWidth(NativeUi.dp(ctx, 56));

        FrameLayout badgeWrap = new FrameLayout(ctx);
        int wrapSize = NativeUi.dp(ctx, 48);
        int boxSize = NativeUi.dp(ctx, 44);
        FrameLayout iconBox = new FrameLayout(ctx);
        int bgColor = entry.checked() ? NativeUi.secondaryContainer(ctx) : NativeUi.surfaceHighest(ctx);
        iconBox.setBackground(NativeUi.shape(ctx, bgColor, 16));
        iconBox.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        if (entry.icon() != null) {
            ImageView iv = new ImageView(ctx);
            Drawable cloned = cloneDrawable(ctx, entry.icon());
            if (!entry.iconNoTint()) {
                int tint = entry.checked() ? NativeUi.onSecondaryContainer(ctx)
                        : NativeUi.color(ctx, android.R.attr.textColorPrimary);
                cloned.setTint(tint);
            }
            iv.setImageDrawable(cloned);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int iconPx = NativeUi.dp(ctx, 24);
            iconBox.addView(iv, new FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER));
        }
        badgeWrap.addView(iconBox, new FrameLayout.LayoutParams(boxSize, boxSize, Gravity.CENTER));

        if (entry.checked()) {
            FrameLayout checkBadge = new FrameLayout(ctx);
            GradientDrawable bg = NativeUi.shape(ctx, NativeUi.accent(ctx), 7);
            bg.setStroke(Math.max(1, NativeUi.dp(ctx, 1)), NativeUi.panelSurface(ctx));
            checkBadge.setBackground(bg);
            ImageView checkIcon = new ImageView(ctx);
            ChromeUiIcon check = new ChromeUiIcon(ctx, Icon.CHECK, 10);
            check.setTint(NativeUi.onAccent(ctx));
            checkIcon.setImageDrawable(check);
            checkBadge.addView(checkIcon, new FrameLayout.LayoutParams(
                    NativeUi.dp(ctx, 10), NativeUi.dp(ctx, 10), Gravity.CENTER));
            int badgePx = NativeUi.dp(ctx, 14);
            badgeWrap.addView(checkBadge, new FrameLayout.LayoutParams(
                    badgePx, badgePx, Gravity.TOP | Gravity.END));
        } else if (entry.showBadge()) {
            View dot = new View(ctx);
            GradientDrawable dotBg = NativeUi.shape(ctx, NativeUi.accent(ctx), 4);
            dotBg.setStroke(Math.max(1, NativeUi.dp(ctx, 1)), NativeUi.panelSurface(ctx));
            dot.setBackground(dotBg);
            int dotPx = NativeUi.dp(ctx, 9);
            FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(dotPx, dotPx, Gravity.TOP | Gravity.END);
            dotLp.topMargin = NativeUi.dp(ctx, 2);
            dotLp.setMarginEnd(NativeUi.dp(ctx, 2));
            badgeWrap.addView(dot, dotLp);
        }
        tile.addView(badgeWrap, new LinearLayout.LayoutParams(wrapSize, wrapSize));

        TextView label = new TextView(ctx);
        label.setText(entry.title());
        label.setTextSize(11);
        label.setMaxLines(2);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER_HORIZONTAL);
        label.setTextColor(entry.checked() ? NativeUi.onSecondaryContainer(ctx)
                : NativeUi.color(ctx, android.R.attr.textColorPrimary));
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(-1, -2);
        labelLp.topMargin = NativeUi.dp(ctx, 4);
        tile.addView(label, labelLp);

        String sep = ModuleStrings.string(ctx, R.string.script_list_separator);
        StringBuilder desc = new StringBuilder(entry.title());
        if (entry.checked()) desc.append(sep).append(ModuleStrings.string(ctx, R.string.bottom_menu_checked));
        if (entry.showBadge()) desc.append(sep).append(ModuleStrings.string(ctx, R.string.bottom_menu_update_badge));
        if (!entry.enabled()) desc.append(sep).append(ModuleStrings.string(ctx, R.string.disabled));
        tile.setContentDescription(desc.toString());

        if (!entry.enabled()) {
            tile.setAlpha(0.38f);
            tile.setEnabled(false);
            tile.setClickable(false);
        } else {
            int rippleColor = (NativeUi.accent(ctx) & 0xffffff) | 0x20000000;
            tile.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor),
                    null, NativeUi.shape(ctx, Color.WHITE, 16)));
            tile.setFocusable(true);
            tile.setOnClickListener(v -> action.run());
        }
        return tile;
    }

    private static void dispatchMenuClick(Activity activity, Object delegate, Object model,
            int itemId, NativeScriptUi ui) {
        if (!ui.alive(activity)) return;
        if (itemId == BottomToolbarConfig.MENU_ID_USERSCRIPTS) {
            ui.panel(activity);
            return;
        }
        if (itemId == BottomToolbarConfig.MENU_ID_ADBLOCK) {
            ui.adblockPanel(activity);
            return;
        }
        Bundle extras = null;
        if (delegate != null && model != null && ChromeHostResolver.has("app_menu_item_extras")) {
            try {
                extras = (Bundle) ChromeHostResolver.call("app_menu_item_extras", delegate, model);
            } catch (Throwable ignored) {}
        }
        try {
            ChromeHostResolver.call("menu_click", activity, itemId, true, extras, null);
        } catch (Throwable failure) {
            Toast.makeText(activity, ModuleStrings.forHost(activity).getString(R.string.action_failed),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private static List<MenuEntry> readLiveEntries(Activity activity, Object delegate) throws IllegalAccessException {
        // Chrome inlines getMenuItems() into its menu presenter. Reproduce its state
        // transition before any asynchronous readability update can use the list.
        Object modelList = BottomBarMenuModel.build(delegate,
                ChromeHostResolver.requireField("app_menu_delegate_readaloud_pos"),
                ChromeHostResolver.requireField("app_menu_delegate_readaloud_added"),
                ChromeHostResolver.requireField("app_menu_delegate_model_list"),
                () -> ChromeHostResolver.call("menu_build", delegate));
        @SuppressWarnings("unchecked")
        List<Object> rows = (List<Object>) ChromeHostResolver.get("menu_items", modelList);
        if (rows == null || rows.isEmpty()) return ensureSyntheticEntries(activity, new ArrayList<>());

        Object kId = ChromeHostResolver.get("menu_key_id", null);
        Object kTitle = ChromeHostResolver.get("menu_key_title", null);
        Object kCondensed = ChromeHostResolver.get("menu_key_title_condensed", null);
        Object kIcon = ChromeHostResolver.get("menu_key_icon", null);
        Object kEnabled = ChromeHostResolver.get("menu_key_enabled", null);
        Object kCheckable = ChromeHostResolver.get("menu_key_checkable", null);
        Object kChecked = ChromeHostResolver.get("menu_key_checked", null);
        Object kBadge = ChromeHostResolver.get("menu_key_icon_show_badge", null);
        Object kNoTint = ChromeHostResolver.get("menu_key_icon_no_tint", null);
        Object kAdditional = ChromeHostResolver.get("menu_key_additional_icons", null);

        Class<?> modelListClass = ChromeHostResolver.requireField("menu_items").getDeclaringClass();
        Resources res = activity.getResources();
        List<MenuEntry> out = new ArrayList<>();
        for (Object row : rows) {
            Object model = ChromeHostResolver.get("menu_row_model", row);
            Map<Object, Object> values = valuesMap(model);
            if (values == null) continue;
            int itemId = readInt(values, kId, 0);
            String stableKey = stableKey(res, itemId);
            if (ICON_ROW_KEY.equals(stableKey)) {
                Object subList = values.get(kAdditional);
                @SuppressWarnings("unchecked")
                List<Object> subRows = modelListClass.isInstance(subList)
                        ? (List<Object>) ChromeHostResolver.get("menu_items", subList) : null;
                if (subRows != null) {
                    for (Object subRow : subRows) {
                        Object subModel = ChromeHostResolver.get("menu_row_model", subRow);
                        Map<Object, Object> subValues = valuesMap(subModel);
                        if (subValues == null) continue;
                        int subId = readInt(subValues, kId, 0);
                        String subKey = stableKey(res, subId);
                        String subTitle = firstNonEmpty(readString(subValues, kCondensed), readString(subValues, kTitle));
                        if (subId == 0 || subKey.isEmpty() || subTitle.isEmpty()) continue;
                        out.add(new MenuEntry(
                                subId,
                                subKey,
                                subTitle,
                                readDrawable(subValues, kIcon),
                                readBool(subValues, kEnabled, true),
                                readBool(subValues, kCheckable, false),
                                readBool(subValues, kChecked, false),
                                readBool(subValues, kBadge, false),
                                readBool(subValues, kNoTint, false),
                                subModel));
                    }
                }
                continue;
            }
            String title = readString(values, kTitle);
            if (itemId == 0 || stableKey.isEmpty() || title.isEmpty()) continue;
            boolean enabled = readBool(values, kEnabled, true);
            boolean checkable = readBool(values, kCheckable, false);
            boolean checked = readBool(values, kChecked, false);
            Object subList = values.get(kAdditional);
            if (modelListClass.isInstance(subList)) {
                @SuppressWarnings("unchecked")
                List<Object> subRows = (List<Object>) ChromeHostResolver.get("menu_items", subList);
                if (subRows != null && !subRows.isEmpty()) {
                    Object subModel = ChromeHostResolver.get("menu_row_model", subRows.get(0));
                    Map<Object, Object> subValues = valuesMap(subModel);
                    if (subValues != null) {
                        if (readBool(subValues, kCheckable, false)) {
                            checkable = true;
                            checked = readBool(subValues, kChecked, false);
                        }
                        if (!hasBool(values, kEnabled)) {
                            enabled = readBool(subValues, kEnabled, enabled);
                        }
                    }
                }
            }
            out.add(new MenuEntry(
                    itemId,
                    stableKey,
                    title,
                    readDrawable(values, kIcon),
                    enabled,
                    checkable,
                    checked,
                    readBool(values, kBadge, false),
                    readBool(values, kNoTint, false),
                    model));
        }
        return ensureSyntheticEntries(activity, out);
    }

    private static List<MenuEntry> ensureSyntheticEntries(Activity activity, List<MenuEntry> out) {
        boolean hasHome = false;
        boolean hasUserscripts = false;
        boolean hasAdblock = false;
        for (MenuEntry entry : out) {
            if ("homepage_menu_id".equals(entry.stableKey())) hasHome = true;
            if (BottomToolbarConfig.SYNTHETIC_USERSCRIPTS.equals(entry.stableKey())) hasUserscripts = true;
            if (BottomToolbarConfig.SYNTHETIC_ADBLOCK.equals(entry.stableKey())) hasAdblock = true;
        }
        Resources strings = ModuleStrings.forHost(activity);
        // Chrome can omit Home from the menu while the toolbar still offers it.
        if (!hasHome) {
            int home = ChromeBottomBarHooks.hostId(activity, "homepage_menu_id");
            if (home != 0) {
                out.add(new MenuEntry(home, "homepage_menu_id", strings.getString(R.string.bottom_bar_action_home),
                        new ChromeUiIcon(activity, Icon.HOME, 24), true, false, false, false, false, null));
            }
        }
        if (!hasUserscripts) {
            out.add(new MenuEntry(
                    BottomToolbarConfig.MENU_ID_USERSCRIPTS,
                    BottomToolbarConfig.SYNTHETIC_USERSCRIPTS,
                    strings.getString(R.string.userscripts),
                    ChromeUiIcon.menu(activity, false),
                    true, false, false, false, false, null));
        }
        if (!hasAdblock) {
            out.add(new MenuEntry(
                    BottomToolbarConfig.MENU_ID_ADBLOCK,
                    BottomToolbarConfig.SYNTHETIC_ADBLOCK,
                    strings.getString(R.string.adblock),
                    ChromeUiIcon.menu(activity, true),
                    true, false, false, false, false, null));
        }
        return out;
    }

    static void attachDragDismiss(Context ctx, View handle, View card, Dialog dialog) {
        int slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        int threshold = NativeUi.dp(ctx, 72);
        handle.setOnTouchListener(new View.OnTouchListener() {
            float startX, startY;
            boolean dragging;
            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        startX = event.getRawX();
                        startY = event.getRawY();
                        dragging = false;
                        view.getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        float delta = event.getRawY() - startY;
                        if (!dragging && delta > slop && delta > Math.abs(event.getRawX() - startX)) {
                            dragging = true;
                        }
                        if (dragging) card.setTranslationY(Math.max(0f, delta));
                        return true;
                    }
                    case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        view.getParent().requestDisallowInterceptTouchEvent(false);
                        if (event.getActionMasked() == MotionEvent.ACTION_UP && dragging
                                && card.getTranslationY() > threshold) {
                            dialog.dismiss();
                        } else {
                            card.animate().translationY(0f).setDuration(180).start();
                        }
                        if (!dragging && event.getActionMasked() == MotionEvent.ACTION_UP) {
                            view.performClick();
                        }
                        return true;
                    }
                    default -> { return false; }
                }
            }
        });
    }

    static String stableKey(Resources res, int itemId) {
        if (itemId == BottomToolbarConfig.MENU_ID_USERSCRIPTS) return BottomToolbarConfig.SYNTHETIC_USERSCRIPTS;
        if (itemId == BottomToolbarConfig.MENU_ID_ADBLOCK) return BottomToolbarConfig.SYNTHETIC_ADBLOCK;
        if (itemId == 0) return "";
        try {
            return res.getResourceEntryName(itemId);
        } catch (Resources.NotFoundException ignored) {
            return "";
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> valuesMap(Object model) {
        if (model == null) return null;
        Object raw = ChromeHostResolver.get("menu_model_values", model);
        return raw instanceof Map<?, ?> map ? (Map<Object, Object>) map : null;
    }

    private static int readInt(Map<Object, Object> values, Object key, int fallback) {
        Object val = key == null ? null : values.get(key);
        return val instanceof Integer i ? i : fallback;
    }

    private static boolean hasBool(Map<Object, Object> values, Object key) {
        Object val = key == null ? null : values.get(key);
        return val instanceof Boolean;
    }

    private static boolean readBool(Map<Object, Object> values, Object key, boolean fallback) {
        Object val = key == null ? null : values.get(key);
        return val instanceof Boolean b ? b : fallback;
    }

    private static String readString(Map<Object, Object> values, Object key) {
        Object val = key == null ? null : values.get(key);
        return val instanceof CharSequence cs ? cs.toString().trim() : "";
    }

    private static Drawable readDrawable(Map<Object, Object> values, Object key) {
        Object val = key == null ? null : values.get(key);
        return val instanceof Drawable d ? d : null;
    }

    private static String firstNonEmpty(String first, String second) {
        return first != null && !first.isEmpty() ? first : (second == null ? "" : second);
    }

    private static Drawable cloneDrawable(Context context, Drawable source) {
        Drawable.ConstantState state = source.getConstantState();
        if (state != null) {
            return state.newDrawable(context.getResources()).mutate();
        }
        return source.mutate();
    }

    /** Draw in scroll coordinates so the capsule follows drags, cancelled swipes and page snaps. */
    private static final class PageIndicator extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int accent, muted, dot, pill, step, trackWidth;
        private final HorizontalSnapPager pager;
        private float position;
        private int active = -1;
        private int tapPage = -1;

        PageIndicator(Context ctx, HorizontalSnapPager pager) {
            super(ctx);
            this.pager = pager;
            accent = NativeUi.accent(ctx);
            muted = NativeUi.color(ctx, android.R.attr.textColorSecondary);
            dot = NativeUi.dp(ctx, 4);
            pill = NativeUi.dp(ctx, 12);
            step = dot + NativeUi.dp(ctx, 4);
            trackWidth = pill + (pager.pageCount - 1) * step;
            setFocusable(true);
            setClickable(true);
            pager.setOnScrollChangeListener((v, x, y, oldX, oldY) ->
                    update((float) x / Math.max(1, v.getWidth())));
            update(0);
        }

        private void update(float page) {
            position = Math.max(0, Math.min(pager.pageCount - 1, page));
            int nearest = Math.round(position);
            if (nearest != active) {
                active = nearest;
                int index = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? pager.pageCount - active : active + 1;
                setContentDescription(String.format(ModuleStrings.string(getContext(),
                        R.string.bottom_menu_page_indicator), index, pager.pageCount));
            }
            invalidate();
        }

        @Override public boolean performClick() {
            super.performClick();
            int direction = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? -1 : 1;
            int target = tapPage >= 0 ? tapPage : (active + direction + pager.pageCount) % pager.pageCount;
            tapPage = -1;
            pager.goToPage(target);
            return true;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                float x = event.getX() - (getWidth() - trackWidth) * 0.5f;
                // Collapse the pill's extra width before mapping a tap to a page.
                x -= Math.max(0, Math.min(pill - dot, x - active * step));
                tapPage = Math.max(0, Math.min(pager.pageCount - 1, Math.round((x - dot * 0.5f) / step)));
            } else {
                tapPage = -1;
            }
            return super.onTouchEvent(event);
        }

        @Override protected void onDraw(Canvas canvas) {
            float start = (getWidth() - trackWidth) * 0.5f;
            float centerY = getHeight() * 0.5f;
            float radius = dot * 0.5f;
            paint.setColor(muted);
            paint.setAlpha(150);
            for (int i = 0; i < pager.pageCount; i++) {
                // A dot switches sides only while completely covered by the capsule.
                float x = start + step * i + (i > position ? pill - dot : 0);
                canvas.drawCircle(x + radius, centerY, radius, paint);
            }
            float left = start + step * position;
            paint.setColor(accent);
            canvas.drawRoundRect(left, centerY - radius, left + pill, centerY + radius, radius, radius, paint);
        }
    }

    /** Pure-Java horizontal snap pager with touch-slop gesture arbitration against sheet drag. */
    @android.annotation.SuppressLint("ViewConstructor") // Programmatic only, requires the page count.
    static final class HorizontalSnapPager extends HorizontalScrollView {
        final LinearLayout pagesRow;
        private final int pageCount;
        private final int touchSlop;
        private final int flingVelocity;
        private VelocityTracker velocity;
        private float downX, downY;
        private boolean horizontalClaimed;
        private int currentPage;
        private int lastPageWidth;

        HorizontalSnapPager(Context context, int pageCount) {
            super(context);
            this.pageCount = Math.max(1, pageCount);
            this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            this.flingVelocity = NativeUi.dp(context, 400);
            setHorizontalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
            pagesRow = new LinearLayout(context);
            pagesRow.setOrientation(LinearLayout.HORIZONTAL);
            addView(pagesRow, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        }

        void goToPage(int target) {
            int clamped = Math.max(0, Math.min(pageCount - 1, target));
            currentPage = clamped;
            int destX = clamped * Math.max(1, getWidth());
            if (ValueAnimator.areAnimatorsEnabled()) smoothScrollTo(destX, 0);
            else scrollTo(destX, 0);
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int pageWidth = MeasureSpec.getSize(widthMeasureSpec);
            if (pageWidth > 0 && pageWidth != lastPageWidth) {
                lastPageWidth = pageWidth;
                for (int i = 0; i < pagesRow.getChildCount(); i++) {
                    View child = pagesRow.getChildAt(i);
                    ViewGroup.LayoutParams lp = child.getLayoutParams();
                    if (lp.width != pageWidth) {
                        lp.width = pageWidth;
                        child.setLayoutParams(lp);
                    }
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (pageCount <= 1) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    downX = ev.getX();
                    downY = ev.getY();
                    horizontalClaimed = false;
                }
                case MotionEvent.ACTION_MOVE -> {
                    float dx = Math.abs(ev.getX() - downX);
                    float dy = Math.abs(ev.getY() - downY);
                    if (dx > touchSlop && dx > dy) {
                        horizontalClaimed = true;
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    horizontalClaimed = false;
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                default -> {}
            }
            return super.onInterceptTouchEvent(ev);
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            if (pageCount <= 1) return false;
            if (velocity == null) velocity = VelocityTracker.obtain();
            velocity.addMovement(ev);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    downX = ev.getX();
                    downY = ev.getY();
                    horizontalClaimed = false;
                }
                case MotionEvent.ACTION_MOVE -> {
                    float dx = Math.abs(ev.getX() - downX);
                    float dy = Math.abs(ev.getY() - downY);
                    if (!horizontalClaimed && dx > touchSlop && dx > dy) {
                        horizontalClaimed = true;
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocity.computeCurrentVelocity(1000);
                    float vx = velocity.getXVelocity();
                    recycleVelocity();
                    getParent().requestDisallowInterceptTouchEvent(false);
                    int pageWidth = Math.max(1, getWidth());
                    int target;
                    if (ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                        target = currentPage;
                    } else if (Math.abs(vx) > flingVelocity) {
                        target = vx < 0 ? currentPage + 1 : currentPage - 1;
                    } else {
                        target = Math.round((float) getScrollX() / pageWidth);
                    }
                    goToPage(target);
                    return true;
                }
                default -> {}
            }
            return super.onTouchEvent(ev);
        }

        @Override protected void onDetachedFromWindow() {
            recycleVelocity();
            super.onDetachedFromWindow();
        }

        private void recycleVelocity() {
            if (velocity != null) {
                velocity.recycle();
                velocity = null;
            }
        }
    }
}
