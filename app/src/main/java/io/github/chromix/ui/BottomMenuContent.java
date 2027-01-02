// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static io.github.chromix.script.BottomToolbarConfig.SYNTHETIC_ADBLOCK;
import static io.github.chromix.script.BottomToolbarConfig.SYNTHETIC_USERSCRIPTS;
import static io.github.chromix.ui.ModuleStrings.string;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.View;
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

    private static final android.animation.ArgbEvaluator COLORS = new android.animation.ArgbEvaluator();
    private static final int GUTTER = 8;
    private static final int TILE_RADIUS = 17;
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
        body.setPadding(dp(16), 0, dp(16), dp(12));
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

    // Use the host's surface and accent tones so private windows retain their own palette.
    private int tileSurface() {
        return (int) COLORS.evaluate(
                .58f, NativeUi.panelSurface(ctx), NativeUi.surface(ctx));
    }

    private int accentSurface() {
        return (int) COLORS.evaluate(
                .45f, NativeUi.surface(ctx), NativeUi.secondaryContainer(ctx));
    }

    private int iconColor() {
        return (int) COLORS.evaluate(
                .50f, muted(), NativeUi.accent(ctx));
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

    private void slot(LinearLayout row, View child) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
        if (row.getChildCount() > 0) lp.setMarginStart(dp(GUTTER));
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
        if (size >= 13) view.setTypeface(MEDIUM);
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

    private void clickable(View v, String description, Runnable action) {
        v.setContentDescription(description);
        v.setMinimumHeight(dp(48));
        v.setFocusable(true);
        v.setForeground(new RippleDrawable(ColorStateList.valueOf((NativeUi.accent(ctx) & 0xffffff) | 0x24000000),
                null, NativeUi.shape(ctx, 0xffffffff, 12)));
        v.setOnClickListener(ignored -> {
            if (actions.current()) action.run();
            else actions.dismiss();
        });
    }

    private View action(String title, Drawable icon, int color, boolean compact, Runnable click) {
        LinearLayout button = row();
        button.setGravity(Gravity.CENTER);
        button.addView(image(icon, !compact && color == textColor() ? iconColor() : color, compact ? 22 : 20));
        if (compact) button.setTooltipText(title);
        else {
            TextView caption = text(title, 13, color);
            caption.setGravity(Gravity.CENTER);
            caption.setPaddingRelative(dp(6), dp(6), 0, dp(6));
            button.addView(caption, new LinearLayout.LayoutParams(-2, -2));
        }
        clickable(button, title, click);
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
            case "recent_tabs_menu_id" -> Icon.HISTORY;
            case "universal_install" -> Icon.HOME;
            case "bookmark_this_page_id", "reload_menu_id" -> null;
            default -> BottomBarSettingsPage.fallbackMenuIcon(key);
        };
        if (icon != null && icon != Icon.MORE) return new ChromeUiIcon(ctx, icon, 24);
        if (entry.icon() != null) return entry.icon();
        return new ChromeUiIcon(ctx, BottomBarSettingsPage.fallbackMenuIcon(
                BottomToolbarConfig.canonicalKey(entry.stableKey())), 24);
    }

    private void bind(View button, MenuEntry entry) {
        bind(button, entry, entry.title());
    }

    private void bind(View button, MenuEntry entry, String description) {
        if (entry.checked()) description += " · " + label(R.string.bottom_menu_checked);
        if (entry.showBadge()) description += " · " + label(R.string.bottom_menu_update_badge);
        clickable(button, description, BottomToolbarConfig.SYNTHETIC_EDIT.equals(entry.stableKey())
                ? actions::edit : () -> actions.select(entry));
        if (!entry.enabled()) {
            button.setEnabled(false);
            button.setAlpha(.38f);
        }
    }

    private void identity() {
        LinearLayout header = row();
        GradientDrawable line = NativeUi.shape(ctx, NativeUi.panelSurface(ctx), 22);
        line.setStroke(Math.max(1, dp(1)), NativeUi.outlineVariant(ctx));
        header.setBackground(line);
        header.setPaddingRelative(dp(14), dp(9), dp(6), dp(9));
        MenuEntry info = sections.fixed().get("info_menu_id");
        LinearLayout site = row();
        Drawable favicon = page != null && page.icon() != null && !page.icon().isRecycled()
                ? new BitmapDrawable(ctx.getResources(), page.icon()) : null;
        ImageView mark = image(favicon == null ? new ChromeUiIcon(ctx, Icon.GLOBE) : favicon,
                favicon == null ? iconColor() : 0, 34);
        if (favicon == null) {
            mark.setBackground(NativeUi.shape(ctx, accentSurface(), 17));
            mark.setPadding(dp(6), dp(6), dp(6), dp(6));
        }
        site.addView(mark);
        LinearLayout titles = column();
        String domain = page == null || page.newTab() ? null : page.domain();
        String title = page == null ? null : page.title();
        if (TextUtils.isEmpty(title)) title = TextUtils.isEmpty(domain) ? "Chrome" : domain;
        TextView name = text(title, 15, textColor());
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        append(titles, name, 0);
        if (!TextUtils.isEmpty(domain) && !domain.equals(title)) {
            TextView host = text(domain, 12, muted());
            host.setSingleLine();
            host.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            append(titles, host, 3);
        }
        titles.setPaddingRelative(dp(8), 0, dp(3), 0);
        site.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(site, new LinearLayout.LayoutParams(0, -2, 1));
        Runnable copy = info == null ? actions.copySiteUrl() : null;
        if (info != null && info.enabled() || copy != null) {
            String description = title + (TextUtils.isEmpty(domain) || domain.equals(title) ? "" : " · " + domain);
            String actionLabel = copy != null ? label(R.string.copy_url) : info.title();
            clickable(site, description + " · " + actionLabel, copy != null ? copy : () -> actions.select(info));
            site.setTooltipText(actionLabel);
        }
        for (String key : BottomToolbarConfig.HEADER_ACTIONS) {
            MenuEntry item = sections.fixed().get(key);
            if (item == null) continue;
            View button = action(item.title(), glyph(item), item.checked() ? NativeUi.accent(ctx) : iconColor(),
                    true, () -> actions.select(item));
            bind(button, item);
            header.addView(button, new LinearLayout.LayoutParams(dp(48), dp(48)));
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
        Drawable exitIcon = ModuleStrings.forHost(ctx).getDrawable(R.drawable.ic_bottom_menu_exit, null);
        View exit = action(label(R.string.menu_exit), exitIcon, NativeUi.error(ctx), false, actions::exit);
        exit.setContentDescription(label(R.string.bottom_menu_exit_browser));
        exit.setBackground(NativeUi.shape(ctx, tileSurface(), TILE_RADIUS));
        slot(footer, exit);
        MenuEntry settings = sections.fixed().get("preferences_id");
        if (settings != null) {
            View button = action(label(R.string.settings), glyph(settings), textColor(), false,
                    () -> actions.select(settings));
            bind(button, settings, label(R.string.settings));
            button.setBackground(NativeUi.shape(ctx, tileSurface(), TILE_RADIUS));
            slot(footer, button);
            ((LinearLayout.LayoutParams) button.getLayoutParams()).weight = 1.35f;
        }
        View collapse = action(label(R.string.menu_collapse), new ChromeUiIcon(ctx, Icon.EXPAND),
                textColor(), false, actions::dismiss);
        collapse.setBackground(NativeUi.shape(ctx, tileSurface(), TILE_RADIUS));
        slot(footer, collapse);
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
        for (int i = 0; i < items.size(); i += columns) {
            LinearLayout line = row();
            append(group, line, GUTTER);
            for (MenuEntry item : items.subList(i, Math.min(i + columns, items.size()))) {
                View button = tile(item, columns, group, line);
                slot(line, button);
            }
            if (expansion != null && expansion.line == line) group.addView(expansion.container);
            if (columns == 2 && line.getChildCount() == 1) {
                View spacer = new View(ctx);
                spacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                slot(line, spacer);
            }
        }
    }

    private View tile(MenuEntry item, int columns, LinearLayout group, LinearLayout line) {
        boolean quick = columns == 4;
        String key = item.stableKey();
        boolean fold = SYNTHETIC_USERSCRIPTS.equals(key) || SYNTHETIC_ADBLOCK.equals(key);
        LinearLayout button = quick ? column() : row();
        button.setGravity(quick ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        button.setPaddingRelative(dp(quick ? 3 : 13), dp(9), dp(quick ? 3 : 10), dp(9));
        int normal = item.checked() ? NativeUi.secondaryContainer(ctx) : quick ? accentSurface() : tileSurface();
        int color = item.checked() ? NativeUi.onSecondaryContainer(ctx) : textColor();
        button.setBackground(NativeUi.shape(ctx, normal, TILE_RADIUS));
        ImageView icon = image(glyph(item), item.iconNoTint() ? 0 : iconColor(), quick ? 25 : 23);
        button.addView(icon);
        LinearLayout labels = column();
        labels.setPaddingRelative(dp(quick ? 0 : 10), dp(quick ? 6 : 0), dp(quick ? 0 : 3), 0);
        String title = BottomBarSettingsPage.menuLabel(ctx, key, item.title());
        TextView name = text(title + (item.showBadge() ? " •" : ""), quick ? 13 : 15, color);
        if (quick) name.setGravity(Gravity.CENTER);
        append(labels, name, 0);
        button.addView(labels, quick ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -2, 1));
        bind(button, item, title);
        button.setMinimumHeight(dp(quick ? 74 : 62));
        if (fold && item.enabled()) {
            ImageView arrow = image(new ChromeUiIcon(ctx, Icon.EXPAND), iconColor(), 26);
            arrow.setPadding(dp(5), dp(5), dp(5), dp(5));
            if (!quick) button.addView(arrow);
            TextView note = text("", 12, muted());
            note.setVisibility(View.GONE);
            if (!quick) append(labels, note, 1);
            Expansion panel;
            if (expansion != null && expansion.key.equals(key)) {
                panel = expansion;
                panel.group.removeView(panel.container);
                note.setText(panel.note.getText());
                note.setVisibility(panel.note.getVisibility());
                panel.bind(button, arrow, note, group, line, normal, title);
                panel.style(true);
            } else {
                panel = new Expansion(key);
                panel.bind(button, arrow, note, group, line, normal, title);
                panel.style(false);
            }
            button.setOnClickListener(v -> {
                if (!actions.current()) { actions.dismiss(); return; }
                boolean collapse = expansion == panel;
                close();
                if (!collapse) panel.start();
            });
        } else if (item.checked()) {
            button.addView(image(new ChromeUiIcon(ctx, Icon.CHECK), color, 16));
        }
        return button;
    }

    private final class Expansion {
        final String key;
        String title;
        LinearLayout button, group, line;
        ImageView arrow;
        TextView note;
        int normal;
        NativeScriptUi.PanelSession session;
        LinearLayout container;

        Expansion(String key) { this.key = key; }

        void bind(LinearLayout button, ImageView arrow, TextView note,
                LinearLayout group, LinearLayout line, int normal, String title) {
            this.title = title;
            this.button = button;
            this.arrow = arrow;
            this.note = note;
            this.group = group;
            this.line = line;
            this.normal = normal;
        }

        void style(boolean open) {
            arrow.setRotation(open ? 180 : 0);
            button.setSelected(open);
            arrow.setImageTintList(ColorStateList.valueOf(open ? NativeUi.onAccent(ctx) : iconColor()));
            arrow.setBackground(NativeUi.shape(ctx, open ? NativeUi.accent(ctx) : NativeUi.surfaceHighest(ctx), 13));
            button.setBackground(NativeUi.shape(ctx, open ? accentSurface() : normal, TILE_RADIUS));
            button.setContentDescription(title + (note.getVisibility() == View.VISIBLE ? " · " + note.getText() : "")
                    + label(open ? R.string.tap_to_collapse : R.string.tap_to_expand));
        }

        void start() {
            expansion = this;
            style(true);
            // Each mount owns a distinct host. A late callback cannot update a reopened panel.
            LinearLayout mount = column();
            container = mount;
            // The entire panel shares one surface. Reserve the accent for the selected tile.
            mount.setPadding(dp(10), dp(4), dp(10), dp(10));
            mount.setBackground(NativeUi.shape(ctx, tileSurface(), TILE_RADIUS));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(GUTTER);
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
