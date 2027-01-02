// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static io.github.chromix.script.BottomToolbarConfig.SYNTHETIC_ADBLOCK;
import static io.github.chromix.script.BottomToolbarConfig.SYNTHETIC_USERSCRIPTS;
import static io.github.chromix.ui.ModuleStrings.string;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.chromix.R;
import io.github.chromix.host.BrowserTabs;
import io.github.chromix.script.BottomToolbarConfig;
import io.github.chromix.ui.BottomBarMenuModel.MenuEntry;
import java.util.List;

/** One scroll owner for the active menu page, including expanded script rows. */
final class BottomMenuContent {
    interface Actions {
        boolean current();
        void dismiss();
        void select(MenuEntry entry);
        Runnable copySiteUrl();
        void edit();
        void exit();
        NativeScriptUi.PanelSession panel(boolean scripts, LinearLayout container, NativeScriptUi.PanelHost host);
    }

    private static final int GUTTER = 8;
    private static final int GRID_GAP = UiMetrics.ROW_GAP;
    private static final int SECTION_GAP = 16;
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final Context ctx;
    private final Actions actions;
    private BottomToolbarConfig.Sections<MenuEntry> sections;
    private final BrowserTabs.Page page;
    final ScrollView scroll;
    private final LinearLayout body;
    private ToolPager pager;
    private Expansion expansion;

    BottomMenuContent(Context context, List<MenuEntry> merged, BrowserTabs.Page page, Actions actions) {
        this.ctx = context;
        this.page = page;
        this.actions = actions;
        sections = BottomToolbarConfig.sections(merged, MenuEntry::stableKey);
        scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        body = column();
        body.setPadding(dp(UiMetrics.ROW_HORIZONTAL), 0, dp(UiMetrics.ROW_HORIZONTAL), dp(12));
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        home(0);
    }

    void refresh(List<MenuEntry> entries) {
        if (!actions.current()) return;
        int oldIndex = pager == null ? 0 : pager.index;
        sections = BottomToolbarConfig.sections(entries, MenuEntry::stableKey);
        pager = null;
        body.removeAllViews();
        home(oldIndex);
        // The old grid can still have a parent in the detached pager.
        if (expansion != null && expansion.group.getRootView() != scroll.getRootView()) close();
    }

    private int dp(int n) { return NativeUi.dp(ctx, n); }
    private String label(int id) { return string(ctx, id); }
    private int textColor() { return NativeUi.color(ctx, android.R.attr.textColorPrimary); }
    private int muted() { return NativeUi.color(ctx, android.R.attr.textColorSecondary); }
    private int cardSurface() { return NativeUi.surfaceContainer(ctx); }
    private int quickSurface() { return NativeUi.surface(ctx); }
    private boolean rtl() {
        return ctx.getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
    }

    private float[] gridRadii(int rowIndex, int totalRows, int colIndex, int rowSize) {
        boolean top = rowIndex == 0;
        boolean bottom = rowIndex == totalRows - 1;
        boolean start = colIndex == 0;
        boolean end = colIndex == rowSize - 1;
        boolean isRtl = rtl();
        float outer = dp(UiMetrics.GROUP_RADIUS);
        float inner = dp(UiMetrics.INNER_RADIUS);
        float tl = top && (isRtl ? end : start) ? outer : inner;
        float tr = top && (isRtl ? start : end) ? outer : inner;
        float br = bottom && (isRtl ? start : end) ? outer : inner;
        float bl = bottom && (isRtl ? end : start) ? outer : inner;
        return new float[]{tl, tl, tr, tr, br, br, bl, bl};
    }

    private static GradientDrawable shape(int color, float[] radii) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadii(radii);
        return drawable;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(ctx);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(ctx);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private void append(LinearLayout parent, View child, int gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        if (parent.getChildCount() > 0) lp.topMargin = dp(gap);
        parent.addView(child, lp);
    }

    private void slot(LinearLayout row, View child, int gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
        if (row.getChildCount() > 0) lp.setMarginStart(dp(gap));
        row.addView(child, lp);
    }

    private LinearLayout section(int gap) {
        LinearLayout box = column();
        append(body, box, gap);
        return box;
    }

    private TextView text(String title, int size, int color) {
        TextView view = new TextView(ctx);
        view.setText(title);
        view.setIncludeFontPadding(false);
        if (size >= 12) view.setTypeface(MEDIUM);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private ImageView image(Drawable source, int color, int size) {
        ImageView iv = new ImageView(ctx);
        Drawable.ConstantState state = source.getConstantState();
        iv.setImageDrawable(state == null ? source : state.newDrawable(ctx.getResources()).mutate());
        if (color != 0) iv.setImageTintList(ColorStateList.valueOf(color));
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        return iv;
    }

    private void clickable(View v, String description, int radiusDp, Runnable action) {
        float r = dp(radiusDp);
        clickable(v, description, new float[]{r, r, r, r, r, r, r, r}, action);
    }

    private void clickable(View v, String description, float[] radii, Runnable action) {
        v.setContentDescription(description);
        v.setMinimumHeight(dp(UiMetrics.CONTROL_HEIGHT));
        NativeUi.selectable(v, radii);
        v.setOnClickListener(ignored -> {
            if (actions.current()) action.run();
            else actions.dismiss();
        });
    }

    private View headerIconAction(MenuEntry item) {
        boolean enabled = item.enabled();
        boolean checked = enabled && item.checked();
        int radius = checked ? 12 : 20;
        int tint = !enabled ? NativeUi.disabledContent(ctx)
                : checked ? NativeUi.onSecondaryContainer(ctx) : textColor();
        LinearLayout button = row();
        button.setGravity(Gravity.CENTER);
        button.addView(image(glyph(item), item.iconNoTint() && enabled ? 0 : tint, 22));
        int fill = checked ? NativeUi.secondaryContainer(ctx) : Color.TRANSPARENT;
        int inset = dp(4);
        button.setBackground(new InsetDrawable(NativeUi.shape(ctx, fill, radius), inset, inset, inset, inset));
        String description = item.title();
        if (item.checked()) description += " · " + label(R.string.bottom_menu_checked);
        if (item.showBadge()) description += " · " + label(R.string.bottom_menu_update_badge);
        clickable(button, description, radius, () -> actions.select(item));
        button.setForeground(new InsetDrawable(button.getForeground(), inset, inset, inset, inset));
        button.setTooltipText(item.title());
        if (!enabled) button.setEnabled(false);
        return button;
    }

    private View footerPillAction(String title, Drawable icon, int color, int radius, int inset, Runnable click) {
        LinearLayout button = row();
        button.setGravity(Gravity.CENTER);
        button.setPaddingRelative(dp(12), 0, dp(12), 0);
        button.addView(image(icon, color, 20));
        TextView caption = text(title, UiMetrics.SUPPORTING, color);
        caption.setGravity(Gravity.CENTER);
        caption.setSingleLine();
        caption.setEllipsize(TextUtils.TruncateAt.END);
        caption.setAutoSizeTextTypeUniformWithConfiguration(10, UiMetrics.SUPPORTING, 1, TypedValue.COMPLEX_UNIT_SP);
        caption.setPaddingRelative(dp(6), 0, 0, 0);
        button.addView(caption, new LinearLayout.LayoutParams(-2, -2));
        button.setBackground(new InsetDrawable(NativeUi.shape(ctx, cardSurface(), radius), 0, inset, 0, inset));
        clickable(button, title, radius, click);
        button.setForeground(new InsetDrawable(button.getForeground(), 0, inset, 0, inset));
        return button;
    }

    private Drawable glyph(MenuEntry entry) {
        if (entry.icon() != null && entry.iconNoTint()) return entry.icon();
        String key = BottomToolbarConfig.canonicalKey(entry.stableKey());
        // Keep the host drawables for stateful actions, including stop/reload and add/edit bookmark.
        Icon icon = switch (key) {
            case "offline_page_id" -> Icon.DOWNLOAD;
            case "reader_mode_menu_id" -> Icon.READER;
            case "new_tab_menu_id" -> Icon.NEW_TAB;
            case "new_incognito_tab_menu_id" -> Icon.PRIVATE;
            case "add_to_group_menu_id" -> Icon.FOLDER;
            case "recent_tabs_menu_id" -> Icon.RECENT_TABS;
            case "universal_install" -> Icon.HOME;
            case "bookmark_this_page_id", "reload_menu_id" -> null;
            default -> BottomBarSettingsPage.fallbackMenuIcon(key);
        };
        if (icon != null && icon != Icon.MORE) return new ChromeUiIcon(ctx, icon, 24);
        if (entry.icon() != null) return entry.icon();
        return new ChromeUiIcon(ctx, BottomBarSettingsPage.fallbackMenuIcon(
                BottomToolbarConfig.canonicalKey(entry.stableKey())), 24);
    }

    private void bind(View button, MenuEntry entry, String description, float[] radii) {
        if (entry.checked()) description += " · " + label(R.string.bottom_menu_checked);
        if (entry.showBadge()) description += " · " + label(R.string.bottom_menu_update_badge);
        clickable(button, description, radii, BottomToolbarConfig.SYNTHETIC_EDIT.equals(entry.stableKey())
                ? actions::edit : () -> actions.select(entry));
        if (!entry.enabled()) button.setEnabled(false);
    }

    private void identity() {
        LinearLayout header = row();
        header.setBackground(NativeUi.shape(ctx, cardSurface(), UiMetrics.GROUP_RADIUS));
        header.setPaddingRelative(dp(12), dp(8), dp(6), dp(8));
        MenuEntry info = sections.fixed().get("info_menu_id");
        LinearLayout site = row();
        Drawable favicon = page != null && page.icon() != null && !page.icon().isRecycled()
                ? new BitmapDrawable(ctx.getResources(), page.icon()) : null;
        ImageView mark = image(favicon == null ? new ChromeUiIcon(ctx, Icon.GLOBE) : favicon,
                favicon == null ? muted() : 0, 36);
        mark.setBackground(NativeUi.shape(ctx, NativeUi.surface(ctx), 18));
        mark.setClipToOutline(true);
        if (favicon == null) {
            mark.setPadding(dp(8), dp(8), dp(8), dp(8));
        }
        site.addView(mark);
        LinearLayout titles = column();
        String domain = page == null || page.newTab() ? null : page.domain();
        String title = page != null && page.isNewTab()
                ? label(NativeUi.isIncognito(ctx) ? R.string.tabs_new_private : R.string.tabs_new)
                : page == null ? null : page.title();
        if (TextUtils.isEmpty(title)) title = TextUtils.isEmpty(domain) ? "Chrome" : domain;
        TextView name = text(title, UiMetrics.ROW_TITLE, textColor());
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        append(titles, name, 0);
        if (!TextUtils.isEmpty(domain) && !domain.equals(title)) {
            TextView host = text(domain, UiMetrics.CAPTION, muted());
            host.setSingleLine();
            host.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            append(titles, host, 3);
        }
        titles.setPaddingRelative(dp(10), 0, dp(4), 0);
        site.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(site, new LinearLayout.LayoutParams(0, -2, 1));
        Runnable copy = info == null ? actions.copySiteUrl() : null;
        if (info != null && info.enabled() || copy != null) {
            String description = title + (TextUtils.isEmpty(domain) || domain.equals(title) ? "" : " · " + domain);
            String actionLabel = copy != null ? label(R.string.copy_url) : info.title();
            clickable(site, description + " · " + actionLabel, 16, copy != null ? copy : () -> actions.select(info));
            site.setTooltipText(actionLabel);
        }
        for (String key : BottomToolbarConfig.HEADER_ACTIONS) {
            MenuEntry item = sections.fixed().get(key);
            if (item == null) continue;
            header.addView(headerIconAction(item), new LinearLayout.LayoutParams(
                    dp(UiMetrics.CONTROL_HEIGHT), dp(UiMetrics.CONTROL_HEIGHT)));
        }
        append(body, header, 0);
    }

    private void home(int index) {
        identity();
        if (!sections.quick().isEmpty()) rows(section(14), sections.quick(), 4);
        List<List<MenuEntry>> pages = BottomToolbarConfig.toolPages(sections.tools());
        if (pages.size() == 1) rows(section(SECTION_GAP), pages.get(0), 2);
        if (pages.size() > 1) {
            pager = new ToolPager(pages, index);
            append(body, pager, SECTION_GAP);
        }
        LinearLayout footer = row();
        int dockRadius = UiMetrics.DOCK_HEIGHT / 2;
        int dockInset = dp(2);
        Drawable exitIcon = ModuleStrings.forHost(ctx).getDrawable(R.drawable.ic_bottom_menu_exit, null);
        View exit = footerPillAction(label(R.string.menu_exit), exitIcon, NativeUi.error(ctx),
                dockRadius, dockInset, actions::exit);
        exit.setContentDescription(label(R.string.bottom_menu_exit_browser));
        slot(footer, exit, GUTTER);
        MenuEntry settings = sections.fixed().get("preferences_id");
        if (settings != null) {
            boolean enabled = settings.enabled();
            int fg = enabled ? textColor() : NativeUi.disabledContent(ctx);
            int bg = enabled ? cardSurface() : NativeUi.disabledContainer(ctx);
            View button = footerPillAction(label(R.string.settings), glyph(settings), fg,
                    dockRadius, dockInset, () -> actions.select(settings));
            button.setBackground(new InsetDrawable(NativeUi.shape(ctx, bg, dockRadius), 0, dockInset, 0, dockInset));
            String description = label(R.string.settings);
            if (settings.checked()) description += " · " + label(R.string.bottom_menu_checked);
            if (settings.showBadge()) description += " · " + label(R.string.bottom_menu_update_badge);
            button.setContentDescription(description);
            if (!enabled) button.setEnabled(false);
            slot(footer, button, GUTTER);
            ((LinearLayout.LayoutParams) button.getLayoutParams()).weight = 1.35f;
        }
        LinearLayout collapse = row();
        collapse.setGravity(Gravity.CENTER);
        collapse.addView(image(new ChromeUiIcon(ctx, Icon.EXPAND), textColor(), 22));
        collapse.setBackground(new InsetDrawable(NativeUi.shape(ctx, cardSurface(), dockRadius),
                dockInset, dockInset, dockInset, dockInset));
        clickable(collapse, label(R.string.menu_collapse), dockRadius, actions::dismiss);
        collapse.setForeground(new InsetDrawable(collapse.getForeground(),
                dockInset, dockInset, dockInset, dockInset));
        collapse.setTooltipText(label(R.string.menu_collapse));
        LinearLayout.LayoutParams collapseLp = new LinearLayout.LayoutParams(
                dp(UiMetrics.CONTROL_HEIGHT), dp(UiMetrics.CONTROL_HEIGHT));
        collapseLp.setMarginStart(dp(GUTTER));
        footer.addView(collapse, collapseLp);
        append(body, footer, pager == null ? SECTION_GAP : 0);
    }

    /** Measure all grids together so short pages never move the surrounding actions. */
    private final class ToolPager extends HorizontalSwipeLayout {
        final FrameLayout grids = new FrameLayout(ctx);
        final LinearLayout dots = row();
        int index;

        ToolPager(List<List<MenuEntry>> pages, int initialIndex) {
            super(ctx);
            index = Math.min(initialIndex, pages.size() - 1);
            addView(grids, new LinearLayout.LayoutParams(-1, -2));
            HorizontalScrollView strip = new HorizontalScrollView(ctx);
            strip.setHorizontalScrollBarEnabled(false);
            strip.setFillViewport(true);
            dots.setGravity(Gravity.CENTER);
            strip.addView(dots, new FrameLayout.LayoutParams(-2, -1));
            strip.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            strip.setFocusable(false);
            addView(strip, new LinearLayout.LayoutParams(-1, dp(24)));
            for (List<MenuEntry> items : pages) {
                LinearLayout grid = column();
                rows(grid, items, 2);
                grids.addView(grid, new FrameLayout.LayoutParams(-1, -2));
                View dot = new View(ctx);
                dot.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(4), dp(4));
                if (dots.getChildCount() > 0) lp.setMarginStart(dp(5));
                dots.addView(dot, lp);
            }
            // Expose one page control for keyboard and screen readers, without individual touch targets.
            dots.setFocusable(true);
            dots.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            dots.setOnKeyListener((v, key, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                int step = switch (key) {
                    case KeyEvent.KEYCODE_DPAD_LEFT -> -direction();
                    case KeyEvent.KEYCODE_DPAD_RIGHT -> direction();
                    default -> 0;
                };
                return move(step);
            });
            dots.setAccessibilityDelegate(new AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setScrollable(true);
                    if (index > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
                    if (index + 1 < pages.size()) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
                }

                @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
                    return switch (action) {
                        case AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> move(1);
                        case AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> move(-1);
                        default -> super.performAccessibilityAction(host, action, args);
                    };
                }
            });
            updateDots();
            position(0, false);
        }

        private int direction() { return getLayoutDirection() == LAYOUT_DIRECTION_RTL ? -1 : 1; }

        @Override boolean canStart(float y) {
            return y < grids.getHeight() && expansion == null;
        }

        @Override void drag(float dx) {
            int next = index + (dx < 0 ? direction() : -direction());
            if (next < 0 || next >= grids.getChildCount()) dx *= .16f;
            position(dx, false);
        }

        @Override void finish(int step) { select(index + step * direction()); }

        void select(int target) {
            if (!actions.current()) { actions.dismiss(); return; }
            int old = index;
            index = Math.max(0, Math.min(grids.getChildCount() - 1, target));
            if (old != index) {
                close();
                updateDots();
                View incoming = grids.getChildAt(index);
                if (incoming.getVisibility() != VISIBLE) {
                    incoming.setTranslationX(Math.signum(index - old) * direction() * getWidth());
                    incoming.setVisibility(VISIBLE);
                }
            }
            position(0, isAttachedToWindow() && ValueAnimator.areAnimatorsEnabled());
        }

        private void position(float dx, boolean animate) {
            int width = getWidth();
            for (int i = 0; i < grids.getChildCount(); i++) {
                View grid = grids.getChildAt(i);
                grid.animate().cancel();
                float target = (i - index) * direction() * width + dx;
                boolean active = i == index;
                grid.setImportantForAccessibility(active ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                        : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                boolean visible = active || Math.abs(target) < width;
                if (animate && (active || grid.getVisibility() == VISIBLE)) {
                    grid.setVisibility(VISIBLE);
                    grid.animate().translationX(target).setDuration(170)
                            .withEndAction(() -> grid.setVisibility(visible ? VISIBLE : INVISIBLE)).start();
                } else {
                    grid.setTranslationX(target);
                    grid.setVisibility(visible ? VISIBLE : INVISIBLE);
                }
            }
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            super.onSizeChanged(w, h, oldW, oldH);
            if (oldW != w) position(0, false);
        }

        private boolean move(int step) {
            if (step == 0 || index + step < 0 || index + step >= grids.getChildCount()) return false;
            select(index + step);
            return true;
        }

        private void updateDots() {
            dots.setContentDescription(ModuleStrings.forHost(ctx).getString(
                    R.string.menu_tools_page, index + 1, dots.getChildCount()));
            for (int i = 0; i < dots.getChildCount(); i++) {
                View dot = dots.getChildAt(i);
                boolean selected = i == index;
                dot.setSelected(selected);
                dot.setBackground(NativeUi.shape(ctx, selected ? NativeUi.accent(ctx) : NativeUi.outlineVariant(ctx), 2));
                dot.getLayoutParams().width = dp(selected ? 14 : 4);
                dot.requestLayout();
            }
            if (dots.isLaidOut() && dots.getWidth() > getWidth()) {
                View mark = dots.getChildAt(index);
                ((HorizontalScrollView) dots.getParent()).smoothScrollTo(
                        mark.getLeft() - (getWidth() - mark.getWidth()) / 2, 0);
            }
        }
    }

    boolean back() {
        if (expansion != null) {
            close();
            return true;
        }
        if (pager == null || pager.index == 0) return false;
        pager.select(0);
        return true;
    }

    void close() {
        Expansion old = expansion;
        expansion = null;
        if (old != null) old.stop();
    }

    private void rows(LinearLayout group, List<MenuEntry> items, int columns) {
        int totalRows = (items.size() + columns - 1) / columns;
        for (int i = 0; i < items.size(); i += columns) {
            int rowIndex = i / columns;
            List<MenuEntry> slice = items.subList(i, Math.min(i + columns, items.size()));
            int rowSize = slice.size();
            boolean lastRow = rowIndex == totalRows - 1;
            LinearLayout line = row();
            append(group, line, GRID_GAP);
            for (int col = 0; col < rowSize; col++) {
                float[] radii = gridRadii(rowIndex, totalRows, col, rowSize);
                View button = tile(slice.get(col), columns, group, line, radii, lastRow);
                slot(line, button, GRID_GAP);
            }
            if (expansion != null && expansion.line == line) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.topMargin = dp(GRID_GAP);
                group.addView(expansion.container, lp);
            }
            if (columns == 2 && line.getChildCount() == 1) {
                View spacer = new View(ctx);
                spacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                slot(line, spacer, GRID_GAP);
            }
        }
    }

    private View tile(MenuEntry item, int columns, LinearLayout group, LinearLayout line,
            float[] radii, boolean lastRow) {
        boolean quick = columns == 4;
        boolean enabled = item.enabled();
        boolean checked = enabled && item.checked();
        String key = item.stableKey();
        boolean fold = SYNTHETIC_USERSCRIPTS.equals(key) || SYNTHETIC_ADBLOCK.equals(key);
        LinearLayout button = quick ? column() : row();
        button.setGravity(quick ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        button.setPaddingRelative(dp(quick ? 4 : 14), dp(quick ? 10 : 8), dp(quick ? 4 : 12), dp(quick ? 10 : 8));
        int normal = !enabled ? NativeUi.disabledContainer(ctx)
                : checked ? NativeUi.secondaryContainer(ctx)
                : quick ? quickSurface() : cardSurface();
        int color = !enabled ? NativeUi.disabledContent(ctx)
                : checked ? NativeUi.onSecondaryContainer(ctx) : textColor();
        button.setBackground(shape(normal, radii));
        button.setClipToOutline(true);
        ImageView icon = image(glyph(item), item.iconNoTint() && enabled ? 0 : color, quick ? 24 : 22);
        button.addView(icon);
        LinearLayout labels = column();
        labels.setPaddingRelative(dp(quick ? 0 : 10), dp(quick ? 6 : 0), dp(quick ? 0 : 4), 0);
        String title = BottomBarSettingsPage.menuLabel(ctx, key, item.title());
        TextView name = text(title + (item.showBadge() ? " •" : ""), quick ? UiMetrics.CAPTION : UiMetrics.BODY, color);
        if (quick) {
            name.setGravity(Gravity.CENTER);
            name.setSingleLine();
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, TypedValue.COMPLEX_UNIT_SP);
        } else {
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
        }
        append(labels, name, 0);
        button.addView(labels, quick ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -2, 1));
        bind(button, item, title, radii);
        button.setMinimumHeight(dp(quick ? 72 : 58));
        if (fold && enabled) {
            ImageView arrow = image(new ChromeUiIcon(ctx, Icon.EXPAND), muted(), 20);
            if (!quick) button.addView(arrow);
            TextView note = text("", UiMetrics.CAPTION, muted());
            note.setVisibility(View.GONE);
            if (!quick) append(labels, note, 1);
            Expansion panel;
            if (expansion != null && expansion.key.equals(key)) {
                panel = expansion;
                panel.group.removeView(panel.container);
                note.setText(panel.note.getText());
                note.setVisibility(panel.note.getVisibility());
                panel.bind(button, icon, name, arrow, note, group, line, normal, color, radii, lastRow, title);
                panel.style(true);
            } else {
                panel = new Expansion(key);
                panel.bind(button, icon, name, arrow, note, group, line, normal, color, radii, lastRow, title);
                panel.style(false);
            }
            button.setOnClickListener(v -> {
                if (!actions.current()) { actions.dismiss(); return; }
                boolean collapse = expansion == panel;
                close();
                if (!collapse) panel.start();
            });
        } else if (checked) {
            button.addView(image(new ChromeUiIcon(ctx, Icon.CHECK), color, 16));
        }
        return button;
    }

    private final class Expansion {
        final String key;
        String title;
        LinearLayout button, group, line;
        ImageView icon, arrow;
        TextView name, note;
        int normal, normalText;
        float[] radii;
        boolean lastRow;
        NativeScriptUi.PanelSession session;
        LinearLayout container;

        Expansion(String key) { this.key = key; }

        void bind(LinearLayout button, ImageView icon, TextView name, ImageView arrow, TextView note,
                LinearLayout group, LinearLayout line, int normal, int normalText, float[] radii,
                boolean lastRow, String title) {
            this.title = title;
            this.button = button;
            this.icon = icon;
            this.name = name;
            this.arrow = arrow;
            this.note = note;
            this.group = group;
            this.line = line;
            this.normal = normal;
            this.normalText = normalText;
            this.radii = radii;
            this.lastRow = lastRow;
        }

        void style(boolean open) {
            arrow.setRotation(open ? 180 : 0);
            button.setSelected(open);
            int fg = open ? NativeUi.onSecondaryContainer(ctx) : normalText;
            icon.setImageTintList(ColorStateList.valueOf(fg));
            name.setTextColor(fg);
            arrow.setImageTintList(ColorStateList.valueOf(open ? NativeUi.onSecondaryContainer(ctx) : muted()));
            button.setBackground(shape(open ? NativeUi.secondaryContainer(ctx) : normal, radii));
            button.setContentDescription(title + (note.getVisibility() == View.VISIBLE ? " · " + note.getText() : "")
                    + label(open ? R.string.tap_to_collapse : R.string.tap_to_expand));
            if (container != null) {
                float inner = dp(UiMetrics.INNER_RADIUS);
                float bottom = dp(lastRow ? UiMetrics.GROUP_RADIUS : UiMetrics.INNER_RADIUS);
                container.setBackground(shape(cardSurface(), new float[]{inner, inner, inner, inner, bottom, bottom, bottom, bottom}));
            }
        }

        void start() {
            expansion = this;
            // Each mount owns a distinct host. A late callback cannot update a reopened panel.
            LinearLayout mount = column();
            container = mount;
            // The entire panel shares one surface. Reserve secondaryContainer for the selected tile.
            mount.setPadding(dp(12), dp(6), dp(12), dp(12));
            style(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(GRID_GAP);
            group.addView(mount, group.indexOfChild(line) + 1, lp);
            NativeScriptUi.PanelHost host = new NativeScriptUi.PanelHost() {
                @Override public boolean embedded() { return true; }
                @Override public boolean inMenu() { return true; }
                @Override public boolean isShowing() { return expansion == Expansion.this && container == mount
                        && scroll.isAttachedToWindow() && scroll.isShown(); }
                @Override public void dismiss() { if (isShowing()) actions.dismiss(); }
                @Override public void notifyChanged(String message, Runnable reload) {
                    if (isShowing()) NativeUi.snackbar(scroll, message, label(R.string.reload_now),
                            reload == null ? null : () -> { if (isShowing() && actions.current()) reload.run(); });
                }
                @Override public int scrollY() { return scroll.getScrollY(); }
                @Override public void scrollTo(int y) {
                    scroll.post(() -> { if (isShowing() && scroll.getScrollY() != y) scroll.scrollTo(0, y); });
                }
                @Override public void summary(String value) {
                    if (!isShowing() || TextUtils.equals(note.getText(), value)) return;
                    note.setText(value);
                    note.setVisibility(View.VISIBLE);
                    style(true);
                }
            };
            try {
                session = actions.panel(SYNTHETIC_USERSCRIPTS.equals(key), mount, host);
                session.start().run();
            } catch (RuntimeException | LinkageError failure) {
                close();
                NativeUi.snackbar(scroll, label(R.string.unavailable), null, null);
            }
        }

        void stop() {
            if (session != null) session.cleanup().run();
            session = null;
            group.removeView(container);
            container = null;
            style(false);
        }
    }
}
