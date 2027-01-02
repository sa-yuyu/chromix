// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static io.github.chromix.script.BottomToolbarConfig.SYNTHETIC_ADBLOCK;
import static io.github.chromix.script.BottomToolbarConfig.SYNTHETIC_EDIT;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One scroll owner for the active menu page: borderless identity, hero bento cards, 4-col icon matrix, and 3-slot dock. */
final class BottomMenuContent {
    record LiveBadge(String value, String subtitle, boolean muted) {}

    interface Actions {
        boolean current();
        void dismiss();
        void select(MenuEntry entry);
        Runnable copySiteUrl();
        void edit();
        void exit();
        NativeScriptUi.PanelSession panel(boolean scripts, LinearLayout container, NativeScriptUi.PanelHost host);
        default LiveBadge adblockBadge() { return null; }
        default LiveBadge scriptsBadge() { return null; }
    }

    private static final int GRID_COLUMNS = 4;
    private static final int DOCK_GAP = 8;
    private static final int SECTION_GAP = 14;
    private static Typeface mediumTypeface() { return Typeface.create("sans-serif-medium", Typeface.NORMAL); }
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
        body.setPadding(dp(18), dp(2), dp(18), dp(12));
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
        if (expansion != null && expansion.hostRow.getRootView() != scroll.getRootView()) close();
    }

    static String formatCompactCount(long count, Locale locale) {
        if (count < 0) return "—";
        Locale loc = locale == null ? Locale.ROOT : locale;
        if (count < 1_000L) return String.format(loc, "%d", count);
        if ("zh".equals(loc.getLanguage())) {
            if (count >= 100_000_000L) return formatUnit(count / 100_000_000.0, "亿", loc, count >= 1_000_000_000L);
            if (count >= 10_000L) return formatUnit(count / 10_000.0, "万", loc, count >= 100_000L);
            return String.format(loc, "%d", count);
        }
        if (count >= 1_000_000L) return formatUnit(count / 1_000_000.0, "M", loc, count >= 10_000_000L);
        return formatUnit(count / 1_000.0, "K", loc, count >= 100_000L);
    }

    private static String formatUnit(double scaled, String suffix, Locale locale, boolean whole) {
        if (whole || Math.abs(scaled - Math.rint(scaled)) < 0.05) {
            return String.format(locale, "%d%s", Math.round(scaled), suffix);
        }
        return String.format(locale, "%.1f%s", scaled, suffix);
    }

    private int dp(int n) { return NativeUi.dp(ctx, n); }
    private String label(int id) { return string(ctx, id); }
    private int textColor() { return NativeUi.color(ctx, android.R.attr.textColorPrimary); }
    private int muted() { return NativeUi.color(ctx, android.R.attr.textColorSecondary); }
    private int cardSurface() { return NativeUi.surfaceContainer(ctx); }
    private int quickSurface() { return NativeUi.surface(ctx); }
    private int hairlineColor() { return (NativeUi.outlineVariant(ctx) & 0x00FFFFFF) | 0x48000000; }
    private boolean isNtp() { return page != null && page.isNewTab(); }

    private static int compositeOver(int overlay, int background) {
        int a = Color.alpha(overlay);
        if (a == 255) return overlay;
        int inv = 255 - a;
        int r = (Color.red(overlay) * a + Color.red(background) * inv + 127) / 255;
        int g = (Color.green(overlay) * a + Color.green(background) * inv + 127) / 255;
        int b = (Color.blue(overlay) * a + Color.blue(background) * inv + 127) / 255;
        return Color.rgb(r, g, b);
    }

    private GradientDrawable solidRounded(int fill, int strokeColor, int strokeDp, int radiusDp) {
        GradientDrawable d = NativeUi.shape(ctx, fill, radiusDp);
        if (strokeDp > 0 && strokeColor != Color.TRANSPARENT) {
            d.setStroke(Math.max(1, dp(strokeDp)), strokeColor);
        }
        return d;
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

    private TextView text(String title, int size, int color) {
        TextView view = new TextView(ctx);
        view.setText(title);
        view.setIncludeFontPadding(false);
        if (size >= 11) view.setTypeface(mediumTypeface());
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
        clickable(v, description, radiusDp, NativeUi.accent(ctx), 0.96f, action);
    }

    private void clickable(View v, String description, int radiusDp, int rippleColor,
                           float pressedScale, Runnable action) {
        v.setContentDescription(description);
        v.setMinimumHeight(dp(UiMetrics.CONTROL_HEIGHT));
        NativeUi.selectable(v, radiusDp, rippleColor);
        NativeUi.pressable(v, pressedScale);
        v.setOnClickListener(ignored -> {
            if (actions.current()) action.run();
            else actions.dismiss();
        });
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
        return new ChromeUiIcon(ctx, BottomBarSettingsPage.fallbackMenuIcon(key), 24);
    }

    private void bindEntryClick(View button, MenuEntry entry, String description, int radiusDp, float pressedScale) {
        if (entry.checked()) description += " · " + label(R.string.bottom_menu_checked);
        if (entry.showBadge()) description += " · " + label(R.string.bottom_menu_update_badge);
        clickable(button, description, radiusDp, NativeUi.accent(ctx), pressedScale,
                SYNTHETIC_EDIT.equals(entry.stableKey()) ? actions::edit : () -> actions.select(entry));
        if (!entry.enabled()) button.setEnabled(false);
    }

    private View headerIconAction(MenuEntry item) {
        boolean enabled = item.enabled();
        boolean checked = enabled && item.checked();
        int radius = checked ? 12 : 20;
        int tint = !enabled ? NativeUi.disabledContent(ctx)
                : checked ? NativeUi.onSecondaryContainer(ctx) : muted();
        LinearLayout button = row();
        button.setGravity(Gravity.CENTER);
        button.addView(image(glyph(item), item.iconNoTint() && enabled ? 0 : tint, 21));
        int fill = checked ? NativeUi.secondaryContainer(ctx) : Color.TRANSPARENT;
        int inset = dp(4);
        button.setBackground(new InsetDrawable(NativeUi.shape(ctx, fill, radius), inset, inset, inset, inset));
        String description = item.title();
        if (item.checked()) description += " · " + label(R.string.bottom_menu_checked);
        if (item.showBadge()) description += " · " + label(R.string.bottom_menu_update_badge);
        clickable(button, description, radius, NativeUi.accent(ctx), 0.90f, () -> actions.select(item));
        button.setForeground(new InsetDrawable(button.getForeground(), inset, inset, inset, inset));
        button.setTooltipText(item.title());
        if (!enabled) button.setEnabled(false);
        return button;
    }

    private void identity() {
        LinearLayout header = row();
        header.setPadding(0, dp(2), 0, dp(2));
        MenuEntry info = sections.fixed().get("info_menu_id");
        LinearLayout site = row();
        boolean incognito = NativeUi.isIncognito(ctx);
        boolean ntp = isNtp();
        Drawable favicon = !ntp && page != null && page.icon() != null && !page.icon().isRecycled()
                ? new BitmapDrawable(ctx.getResources(), page.icon()) : null;
        FrameLayout markBox = new FrameLayout(ctx);
        markBox.setBackground(NativeUi.shape(ctx, favicon == null ? cardSurface() : Color.TRANSPARENT, 14));
        markBox.setClipToOutline(true);
        if (favicon != null) {
            ImageView mark = new ImageView(ctx);
            mark.setImageDrawable(favicon);
            mark.setScaleType(ImageView.ScaleType.CENTER_CROP);
            mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            markBox.addView(mark, new FrameLayout.LayoutParams(-1, -1));
        } else {
            ImageView mark = new ImageView(ctx);
            ChromeUiIcon fallback = new ChromeUiIcon(ctx, ntp && incognito ? Icon.PRIVATE : Icon.GLOBE, 22);
            fallback.setTint(muted());
            mark.setImageDrawable(fallback);
            mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            markBox.addView(mark, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        }
        site.addView(markBox, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout titles = column();
        String domain = page == null || page.newTab() ? null : page.domain();
        String title = ntp
                ? label(incognito ? R.string.tabs_new_private : R.string.tabs_new)
                : page == null ? null : page.title();
        if (TextUtils.isEmpty(title)) title = TextUtils.isEmpty(domain) ? "Chrome" : domain;
        TextView name = text(title, UiMetrics.ROW_TITLE, textColor());
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        append(titles, name, 0);
        if (!ntp && !TextUtils.isEmpty(domain) && !domain.equals(title)) {
            TextView host = text(domain, UiMetrics.CAPTION, muted());
            host.setTypeface(Typeface.DEFAULT);
            host.setSingleLine();
            host.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            append(titles, host, 3);
        }
        titles.setPaddingRelative(dp(12), 0, dp(4), 0);
        site.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(site, new LinearLayout.LayoutParams(0, -2, 1));

        Runnable copy = info == null ? actions.copySiteUrl() : null;
        if (info != null && info.enabled() || copy != null) {
            String description = title + (TextUtils.isEmpty(domain) || domain.equals(title) ? "" : " · " + domain);
            String actionLabel = copy != null ? label(R.string.copy_url) : info.title();
            clickable(site, description + " · " + actionLabel, 14, NativeUi.accent(ctx), 0.98f,
                    copy != null ? copy : () -> actions.select(info));
            site.setTooltipText(actionLabel);
        }
        for (String key : BottomToolbarConfig.HEADER_ACTIONS) {
            MenuEntry item = sections.fixed().get(key);
            if (item == null) continue;
            // On NTP, hide invalid disabled bookmark/share actions so the header stays spotless.
            if (ntp && !item.enabled()
                    && ("bookmark_this_page_id".equals(key) || "share_menu_id".equals(key))) continue;
            header.addView(headerIconAction(item), new LinearLayout.LayoutParams(
                    dp(UiMetrics.CONTROL_HEIGHT), dp(UiMetrics.CONTROL_HEIGHT)));
        }
        append(body, header, 0);
    }

    private void home(int index) {
        identity();

        List<MenuEntry> combined = new ArrayList<>(sections.quick().size() + sections.tools().size());
        combined.addAll(sections.quick());
        combined.addAll(sections.tools());

        List<MenuEntry> heroes = new ArrayList<>(2);
        List<MenuEntry> remaining = new ArrayList<>(combined.size());
        for (MenuEntry entry : combined) {
            String key = BottomToolbarConfig.canonicalKey(entry.stableKey());
            if (SYNTHETIC_ADBLOCK.equals(key) || SYNTHETIC_USERSCRIPTS.equals(key)) {
                heroes.add(entry);
            } else {
                remaining.add(entry);
            }
        }

        if (!heroes.isEmpty()) {
            heroBento(heroes);
        }

        if (!remaining.isEmpty()) {
            appendMatrix(remaining, index);
        }

        footer();
    }

    private void heroBento(List<MenuEntry> heroes) {
        LinearLayout bentoRow = row();
        bentoRow.setBaselineAligned(false);
        for (MenuEntry entry : heroes) {
            View card = bentoCard(entry, bentoRow);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
            if (bentoRow.getChildCount() > 0) lp.setMarginStart(dp(10));
            bentoRow.addView(card, lp);
        }
        append(body, bentoRow, SECTION_GAP);
        if (expansion != null && expansion.hostRow == bentoRow) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(8);
            body.addView(expansion.container, lp);
        }
    }

    private View bentoCard(MenuEntry entry, LinearLayout bentoRow) {
        String key = BottomToolbarConfig.canonicalKey(entry.stableKey());
        boolean isScripts = SYNTHETIC_USERSCRIPTS.equals(key);
        boolean incognito = NativeUi.isIncognito(ctx);
        boolean dark = NativeUi.dark(ctx);
        boolean enabled = entry.enabled();
        LiveBadge badge = isScripts ? actions.scriptsBadge() : actions.adblockBadge();

        int accentColor = NativeUi.accent(ctx);
        int fill = !enabled ? NativeUi.disabledContainer(ctx)
                : incognito ? UiPalette.incognito().surface
                : compositeOver((accentColor & 0x00FFFFFF) | (dark ? 0x2E000000 : 0x1F000000), cardSurface());
        int strokeColor = hairlineColor();
        int normalText = enabled ? textColor() : NativeUi.disabledContent(ctx);
        int normalIconTint = enabled ? accentColor : NativeUi.disabledContent(ctx);
        int iconBacking = incognito ? 0x16FFFFFF : dark ? 0x14FFFFFF : 0xA6FFFFFF;

        LinearLayout card = column();
        card.setMinimumHeight(dp(86));
        card.setPadding(dp(14), dp(13), dp(14), dp(12));
        card.setBackground(solidRounded(fill, strokeColor, 1, 22));
        card.setClipToOutline(true);

        // Top row: icon squircle badge + optical tabular numeral
        LinearLayout top = row();
        top.setGravity(Gravity.TOP);
        FrameLayout badgeBox = new FrameLayout(ctx);
        badgeBox.setBackground(NativeUi.shape(ctx, iconBacking, 11));
        badgeBox.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        ImageView icon = new ImageView(ctx);
        Drawable drawable = glyph(entry);
        Drawable.ConstantState st = drawable.getConstantState();
        Drawable copy = st == null ? drawable : st.newDrawable(ctx.getResources()).mutate();
        copy.setTint(normalIconTint);
        icon.setImageDrawable(copy);
        badgeBox.addView(icon, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        top.addView(badgeBox, new LinearLayout.LayoutParams(dp(34), dp(34)));

        View spacer = new View(ctx);
        spacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        top.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1));

        TextView numeral = text(badge == null ? "" : badge.value(), 25,
                badge != null && badge.muted() ? NativeUi.disabledContent(ctx) : normalText);
        numeral.setFontFeatureSettings("tnum");
        numeral.setLetterSpacing(-0.04f);
        numeral.setSingleLine();
        numeral.setVisibility(badge == null || TextUtils.isEmpty(badge.value()) ? View.GONE : View.VISIBLE);
        top.addView(numeral, new LinearLayout.LayoutParams(-2, -2));
        card.addView(top, new LinearLayout.LayoutParams(-1, -2));

        // Bottom row: title + subtitle + chevron
        LinearLayout bottom = row();
        bottom.setGravity(Gravity.BOTTOM);
        LinearLayout labels = column();
        String title = BottomBarSettingsPage.menuLabel(ctx, key, entry.title());
        TextView name = text(title, UiMetrics.SUPPORTING, normalText);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        append(labels, name, 0);

        TextView note = text(badge == null ? "" : badge.subtitle(), 11, muted());
        note.setTypeface(Typeface.DEFAULT);
        note.setSingleLine();
        note.setEllipsize(TextUtils.TruncateAt.END);
        note.setVisibility(badge == null || TextUtils.isEmpty(badge.subtitle()) ? View.GONE : View.VISIBLE);
        append(labels, note, 2);
        bottom.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));

        ImageView arrow = image(new ChromeUiIcon(ctx, Icon.EXPAND, 16), muted(), 16);
        LinearLayout.LayoutParams arrowLp = (LinearLayout.LayoutParams) arrow.getLayoutParams();
        arrowLp.setMarginStart(dp(4));
        arrowLp.bottomMargin = dp(2);
        bottom.addView(arrow, arrowLp);

        LinearLayout.LayoutParams bottomLp = new LinearLayout.LayoutParams(-1, -2);
        bottomLp.topMargin = dp(10);
        card.addView(bottom, bottomLp);

        bindEntryClick(card, entry, title, 22, 0.96f);
        if (enabled) {
            Expansion panel;
            if (expansion != null && expansion.key.equals(key)) {
                panel = expansion;
                if (panel.container != null && panel.container.getParent() instanceof LinearLayout prev) {
                    prev.removeView(panel.container);
                }
                if (!TextUtils.isEmpty(panel.lastNumeral)) {
                    numeral.setText(panel.lastNumeral);
                    numeral.setVisibility(View.VISIBLE);
                }
                if (!TextUtils.isEmpty(panel.lastSummary)) {
                    note.setText(panel.lastSummary);
                    note.setVisibility(View.VISIBLE);
                }
                boolean muted = TextUtils.isEmpty(panel.lastNumeral)
                        ? badge != null && badge.muted()
                        : "—".equals(panel.lastNumeral);
                panel.bind(card, icon, name, arrow, note, numeral, bentoRow,
                        fill, strokeColor, normalText, normalIconTint, muted, title);
                panel.style(true);
            } else {
                panel = new Expansion(key);
                panel.bind(card, icon, name, arrow, note, numeral, bentoRow,
                        fill, strokeColor, normalText, normalIconTint,
                        badge != null && badge.muted(), title);
                panel.style(false);
            }
            card.setOnClickListener(v -> {
                if (!actions.current()) { actions.dismiss(); return; }
                boolean collapse = expansion == panel;
                close();
                if (!collapse) panel.start();
            });
        }
        return card;
    }

    private void appendMatrix(List<MenuEntry> items, int index) {
        List<List<MenuEntry>> pages = BottomToolbarConfig.toolPages(items);
        if (pages.size() == 1) {
            LinearLayout grid = column();
            iconRows(grid, pages.get(0));
            append(body, grid, SECTION_GAP);
        } else if (pages.size() > 1) {
            pager = new ToolPager(pages, index);
            append(body, pager, SECTION_GAP);
        }
    }

    private void iconRows(LinearLayout grid, List<MenuEntry> items) {
        for (int i = 0; i < items.size(); i += GRID_COLUMNS) {
            LinearLayout line = row();
            line.setGravity(Gravity.TOP);
            int end = Math.min(i + GRID_COLUMNS, items.size());
            for (int col = i; col < end; col++) {
                View cell = iconCell(items.get(col));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
                if (col > i) lp.setMarginStart(dp(6));
                line.addView(cell, lp);
            }
            for (int pad = end - i; pad < GRID_COLUMNS; pad++) {
                View spacer = new View(ctx);
                spacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1);
                lp.setMarginStart(dp(6));
                line.addView(spacer, lp);
            }
            append(grid, line, 12);
        }
    }

    private View iconCell(MenuEntry item) {
        boolean enabled = item.enabled();
        boolean checked = enabled && item.checked();
        String key = item.stableKey();
        String title = BottomBarSettingsPage.menuLabel(ctx, key, item.title());

        LinearLayout cell = column();
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setMinimumWidth(dp(UiMetrics.CONTROL_HEIGHT));
        cell.setMinimumHeight(dp(74));
        cell.setPadding(dp(2), dp(2), dp(2), dp(2));

        FrameLayout squircle = new FrameLayout(ctx);
        int sqRadius = checked ? 14 : 18;
        int sqFill = !enabled ? NativeUi.disabledContainer(ctx)
                : checked ? NativeUi.secondaryContainer(ctx) : quickSurface();
        int fgTint = !enabled ? NativeUi.disabledContent(ctx)
                : checked ? NativeUi.onSecondaryContainer(ctx) : textColor();
        squircle.setBackground(NativeUi.shape(ctx, sqFill, sqRadius));
        squircle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        ImageView icon = new ImageView(ctx);
        Drawable drawable = glyph(item);
        Drawable.ConstantState st = drawable.getConstantState();
        Drawable copy = st == null ? drawable : st.newDrawable(ctx.getResources()).mutate();
        if (!(item.iconNoTint() && enabled)) copy.setTint(fgTint);
        icon.setImageDrawable(copy);
        squircle.addView(icon, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));

        if (checked) {
            View dot = new View(ctx);
            dot.setBackground(NativeUi.shape(ctx, NativeUi.accent(ctx), 3));
            FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(dp(6), dp(6), Gravity.TOP | Gravity.END);
            dotLp.topMargin = dp(6);
            dotLp.setMarginEnd(dp(6));
            squircle.addView(dot, dotLp);
        }
        cell.addView(squircle, new LinearLayout.LayoutParams(dp(52), dp(52)));

        TextView caption = text(title + (item.showBadge() ? " •" : ""), UiMetrics.CAPTION,
                !enabled ? NativeUi.disabledContent(ctx) : checked ? textColor() : muted());
        caption.setGravity(Gravity.CENTER);
        caption.setSingleLine();
        caption.setEllipsize(TextUtils.TruncateAt.END);
        caption.setAutoSizeTextTypeUniformWithConfiguration(10, 12, 1, TypedValue.COMPLEX_UNIT_SP);
        if (!checked) caption.setTypeface(Typeface.DEFAULT);
        LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(-1, -2);
        capLp.topMargin = dp(6);
        cell.addView(caption, capLp);

        bindEntryClick(cell, item, title, 16, 0.92f);
        return cell;
    }

    private void footer() {
        LinearLayout footer = row();
        int dockHeight = dp(UiMetrics.CONTROL_HEIGHT);
        int inset = dp(1);
        int stroke = hairlineColor();

        boolean dark = NativeUi.dark(ctx) || NativeUi.isIncognito(ctx);
        Drawable exitIcon = ModuleStrings.forHost(ctx).getDrawable(R.drawable.ic_bottom_menu_exit, null);
        LinearLayout exit = row();
        exit.setGravity(Gravity.CENTER);
        exit.addView(image(exitIcon, NativeUi.error(ctx), 20));
        Drawable exitBg = dark
                ? solidRounded(cardSurface(), stroke, 1, 23)
                : NativeUi.shape(ctx, NativeUi.errorContainer(ctx), 23);
        exit.setBackground(new InsetDrawable(exitBg, inset, inset, inset, inset));
        clickable(exit, label(R.string.bottom_menu_exit_browser), 23, NativeUi.error(ctx), 0.92f, actions::exit);
        exit.setForeground(new InsetDrawable(exit.getForeground(), inset, inset, inset, inset));
        exit.setTooltipText(label(R.string.menu_exit));
        footer.addView(exit, new LinearLayout.LayoutParams(dockHeight, dockHeight));

        MenuEntry settings = sections.fixed().get("preferences_id");
        if (settings != null) {
            boolean enabled = settings.enabled();
            int fg = enabled ? textColor() : NativeUi.disabledContent(ctx);
            int bg = enabled ? cardSurface() : NativeUi.disabledContainer(ctx);
            LinearLayout btn = row();
            btn.setGravity(Gravity.CENTER);
            btn.setPaddingRelative(dp(16), 0, dp(16), 0);
            btn.addView(image(glyph(settings), fg, 20));
            TextView caption = text(label(R.string.settings), UiMetrics.SUPPORTING, fg);
            caption.setGravity(Gravity.CENTER);
            caption.setSingleLine();
            caption.setEllipsize(TextUtils.TruncateAt.END);
            caption.setAutoSizeTextTypeUniformWithConfiguration(10, UiMetrics.SUPPORTING, 1, TypedValue.COMPLEX_UNIT_SP);
            caption.setPaddingRelative(dp(7), 0, 0, 0);
            btn.addView(caption, new LinearLayout.LayoutParams(-2, -2));
            btn.setBackground(new InsetDrawable(solidRounded(bg, enabled ? stroke : Color.TRANSPARENT, enabled ? 1 : 0, 23),
                    0, inset, 0, inset));
            String description = label(R.string.settings);
            if (settings.checked()) description += " · " + label(R.string.bottom_menu_checked);
            if (settings.showBadge()) description += " · " + label(R.string.bottom_menu_update_badge);
            clickable(btn, description, 23, NativeUi.accent(ctx), 0.97f, () -> actions.select(settings));
            btn.setForeground(new InsetDrawable(btn.getForeground(), 0, inset, 0, inset));
            if (!enabled) btn.setEnabled(false);
            LinearLayout.LayoutParams setLp = new LinearLayout.LayoutParams(0, dockHeight, 1);
            setLp.setMarginStart(dp(DOCK_GAP));
            footer.addView(btn, setLp);
        } else {
            View spacer = new View(ctx);
            spacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams spacerLp = new LinearLayout.LayoutParams(0, 1, 1);
            spacerLp.setMarginStart(dp(DOCK_GAP));
            footer.addView(spacer, spacerLp);
        }

        LinearLayout collapse = row();
        collapse.setGravity(Gravity.CENTER);
        collapse.addView(image(new ChromeUiIcon(ctx, Icon.EXPAND, 20), textColor(), 20));
        collapse.setBackground(new InsetDrawable(solidRounded(cardSurface(), stroke, 1, 23), inset, inset, inset, inset));
        clickable(collapse, label(R.string.menu_collapse), 23, NativeUi.accent(ctx), 0.92f, actions::dismiss);
        collapse.setForeground(new InsetDrawable(collapse.getForeground(), inset, inset, inset, inset));
        collapse.setTooltipText(label(R.string.menu_collapse));
        LinearLayout.LayoutParams collapseLp = new LinearLayout.LayoutParams(dockHeight, dockHeight);
        collapseLp.setMarginStart(dp(DOCK_GAP));
        footer.addView(collapse, collapseLp);

        append(body, footer, pager == null ? SECTION_GAP : 4);
    }

    /** Measure all icon matrix pages together so short pages never jump the surrounding layout. */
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
                iconRows(grid, items);
                grids.addView(grid, new FrameLayout.LayoutParams(-1, -2));
                View dot = new View(ctx);
                dot.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(4), dp(4));
                if (dots.getChildCount() > 0) lp.setMarginStart(dp(5));
                dots.addView(dot, lp);
            }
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

    private final class Expansion {
        final String key;
        String title;
        String lastNumeral = "";
        String lastSummary = "";
        LinearLayout card, hostRow;
        ImageView icon, arrow;
        TextView name, note, numeral;
        int normalFill, normalStroke, normalText, normalIconTint;
        boolean mutedNumeral;
        NativeScriptUi.PanelSession session;
        LinearLayout container;

        Expansion(String key) { this.key = key; }

        void bind(LinearLayout card, ImageView icon, TextView name, ImageView arrow, TextView note,
                TextView numeral, LinearLayout hostRow, int normalFill, int normalStroke,
                int normalText, int normalIconTint, boolean mutedNumeral, String title) {
            this.title = title;
            this.card = card;
            this.icon = icon;
            this.name = name;
            this.arrow = arrow;
            this.note = note;
            this.numeral = numeral;
            this.hostRow = hostRow;
            this.normalFill = normalFill;
            this.normalStroke = normalStroke;
            this.normalText = normalText;
            this.normalIconTint = normalIconTint;
            this.mutedNumeral = mutedNumeral;
        }

        void style(boolean open) {
            float targetRotation = open ? 180f : 0f;
            arrow.animate().cancel();
            if (arrow.isAttachedToWindow() && ValueAnimator.areAnimatorsEnabled()) {
                arrow.animate().rotation(targetRotation).setDuration(180)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
            } else {
                arrow.setRotation(targetRotation);
            }
            card.setSelected(open);
            int fg = open ? NativeUi.onSecondaryContainer(ctx) : normalText;
            icon.getDrawable().setTint(normalIconTint);
            name.setTextColor(fg);
            note.setTextColor(open ? (fg & 0x00FFFFFF) | 0xCC000000 : muted());
            numeral.setTextColor(open ? NativeUi.onSecondaryContainer(ctx)
                    : mutedNumeral ? NativeUi.disabledContent(ctx) : normalText);
            arrow.setImageTintList(ColorStateList.valueOf(open ? NativeUi.onSecondaryContainer(ctx) : muted()));
            card.setBackground(open
                    ? solidRounded(NativeUi.secondaryContainer(ctx), NativeUi.accent(ctx), 2, 22)
                    : solidRounded(normalFill, normalStroke, 1, 22));
            card.setContentDescription(title + (note.getVisibility() == View.VISIBLE ? " · " + note.getText() : "")
                    + label(open ? R.string.tap_to_collapse : R.string.tap_to_expand));
            if (container != null) {
                container.setBackground(solidRounded(cardSurface(), hairlineColor(), 1, 20));
            }
        }

        void start() {
            expansion = this;
            LinearLayout mount = column();
            container = mount;
            mount.setPadding(dp(10), dp(10), dp(10), dp(10));
            style(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(8);
            body.addView(mount, body.indexOfChild(hostRow) + 1, lp);
            if (ValueAnimator.areAnimatorsEnabled()) {
                mount.setAlpha(0f);
                mount.setTranslationY(-dp(8));
                mount.animate().alpha(1f).translationY(0f).setDuration(180)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
            }
            NativeScriptUi.PanelHost host = new NativeScriptUi.PanelHost() {
                @Override public boolean embedded() { return true; }
                @Override public boolean inMenu() { return true; }
                @Override public boolean isShowing() {
                    return expansion == Expansion.this && container == mount
                            && scroll.isAttachedToWindow() && scroll.isShown();
                }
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
                    badge(null, value);
                }
                @Override public void badge(String value, String summaryValue) {
                    if (!isShowing()) return;
                    boolean changed = false;
                    if (value != null && !TextUtils.equals(numeral.getText(), value)) {
                        lastNumeral = value;
                        mutedNumeral = "—".equals(value);
                        numeral.setText(lastNumeral);
                        numeral.setVisibility(lastNumeral.isEmpty() ? View.GONE : View.VISIBLE);
                        changed = true;
                    }
                    if (summaryValue != null && !TextUtils.equals(note.getText(), summaryValue)) {
                        lastSummary = summaryValue;
                        note.setText(lastSummary);
                        note.setVisibility(lastSummary.isEmpty() ? View.GONE : View.VISIBLE);
                        changed = true;
                    }
                    if (changed) style(true);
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
            if (container != null) {
                container.animate().cancel();
                body.removeView(container);
            }
            container = null;
            style(false);
        }
    }
}
