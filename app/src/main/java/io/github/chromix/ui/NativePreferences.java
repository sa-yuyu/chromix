package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;



import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Chrome-like settings groups built solely from Android framework Views. */
final class NativePreferences {
    final Object screen = new Object();
    final LinearLayout contents;
    final View root;
    private final ChromeSettingsPages.Page page;
    private final android.app.Activity activity;
    private final Context context;
    private final Consumer<String> navigate;
    private final List<Row> choices = new ArrayList<>();
    private Group defaultGroup;

    NativePreferences(ChromeSettingsPages.Page page, Consumer<String> navigate) {
        this.page = page;
        this.activity = page.activity;
        this.navigate = navigate;
        context = NativeUi.settingsContext(page.activity);
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(NativeUi.surface(context));
        scroll.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        scroll.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        contents = new LinearLayout(context); contents.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(contents, new ScrollView.LayoutParams(-1, -2));
        root = NativeScriptUi.settingsFrame(context, scroll,
                (left, right) -> contents.setPadding(left, dp(12), right, dp(16)));
        Runnable save = page.saveState;
        page.saveState = () -> { save.run(); page.args.putInt("native_scroll_y", scroll.getScrollY()); };
        scroll.post(() -> scroll.scrollTo(0, page.args.getInt("native_scroll_y")));
    }

    private int dp(int value) { return NativeUi.dp(context, value); }
    private Group group(Object parent) {
        if (parent != screen) return (Group) parent;
        if (defaultGroup == null) defaultGroup = newGroup();
        return defaultGroup;
    }
    private Group newGroup() {
        Group group = new Group(context);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(16); contents.addView(group, params);
        return group;
    }
    Object category(String title) {
        defaultGroup = null;
        TextView heading = label(title, 14, NativeUi.accent(context));
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setPaddingRelative(dp(16), dp(12), dp(16), dp(8));
        heading.setAccessibilityHeading(true);
        contents.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        return newGroup();
    }
    Object row(Object parent, String title, String summary, Runnable action) {
        Row row = new Row(title, summary);
        if (action != null) {
            NativeUi.selectable(row);
            row.setOnClickListener(view -> {
                try { action.run(); }
                catch (RuntimeException failure) { NativeUi.snackbar(row, string(activity, R.string.action_failed_label) + failure.getMessage(), null, null); }
            });
        }
        group(parent).append(row);
        return row;
    }
    Object link(Object parent, String title, String summary, String route) {
        return row(parent, title, summary, () -> navigate.accept(route));
    }
    Object linkWithArrow(Object parent, String title, String route) {
        Row row = (Row) link(parent, title, "", route);
        View arrow = AboutPage.chevronView(context, NativeUi.color(context, android.R.attr.textColorSecondary));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(18), dp(18));
        params.setMarginStart(dp(12));
        row.addView(arrow, params);
        return row;
    }
    Consumer<ChromeCompatibility.Status> compatibility(Object parent) {
        Row row = (Row) linkWithArrow(parent, string(activity, R.string.compatibility_status), "hooks");
        row.description.setCompoundDrawablePadding(dp(6));
        return status -> {
            row.summary(string(activity, status.label));
            var dot = new android.graphics.drawable.GradientDrawable();
            dot.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            dot.setSize(dp(9), dp(9));
            dot.setColor(switch (status) {
                case FULL -> NativeUi.success(context);
                case PARTIAL -> NativeUi.warning(context);
                case NONE -> NativeUi.error(context);
                case UNKNOWN -> NativeUi.color(context, android.R.attr.textColorSecondary);
            });
            row.description.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null);
        };
    }
    void summary(Object row, String value) { ((Row) row).summary(value); }
    void checked(Object row, boolean checked) { ((Row) row).checked(checked); }
    void enabled(Object row, boolean enabled) { ((Row) row).enabled(enabled); }
    void choiceVisible(Object item, boolean visible) {
        Row row = (Row) item;
        int visibility = visible ? View.VISIBLE : View.GONE;
        if (row.getVisibility() == visibility) return;
        row.setVisibility(visibility);
        if (row.getParent() instanceof Group group) group.restyle();
    }
    void refreshChoices() { for (Row row : choices) row.checked(row.value.getAsBoolean()); }

    DropDown dropdown(Object parent, String title, Consumer<Integer> change) {
        return new DropDown(parent, title, change);
    }

    final class DropDown {
        record Option(String title, String subtitle, android.graphics.drawable.Drawable icon) { }

        private final Row row;
        private final String title;
        private final Consumer<Integer> change;
        private final TextView valueView;
        private final List<Option> options = new ArrayList<>();
        private String dialogSubtitle = "";
        private int selected = -1;

        DropDown(Object parent, String title, Consumer<Integer> change) {
            this.title = title;
            this.change = change;
            row = new Row(title, "");
            valueView = label("", 14, NativeUi.color(context, android.R.attr.textColorSecondary));
            valueView.setTextColor(NativeUi.enabledColors(NativeUi.color(context, android.R.attr.textColorSecondary)));
            valueView.setSingleLine(true);
            valueView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            valueView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(-2, -2);
            valLp.setMarginStart(dp(12));
            row.addView(valueView, valLp);

            View chevron = AboutPage.chevronView(context, NativeUi.color(context, android.R.attr.textColorSecondary));
            LinearLayout.LayoutParams chevLp = new LinearLayout.LayoutParams(dp(18), dp(18));
            chevLp.setMarginStart(dp(4));
            row.addView(chevron, chevLp);

            NativeUi.selectable(row);
            row.setOnClickListener(view -> showPicker());
            group(parent).append(row);
        }

        void dialogSubtitle(String text) {
            this.dialogSubtitle = text == null ? "" : text;
        }

        void options(List<Option> items, int index) {
            options.clear();
            options.addAll(items);
            selected = index;
            String current = (index >= 0 && index < options.size()) ? options.get(index).title() : "";
            valueView.setText(current);
            row.setContentDescription(current.isEmpty() ? title : title + ", " + current);
        }

        private void showPicker() {
            if (options.isEmpty() || activity.isFinishing() || activity.isDestroyed()) return;
            android.app.Dialog dialog = page.dialog(title);
            List<Option> displayed = List.copyOf(options);
            LinearLayout box = pickerContent(dialog.getContext(), title, dialogSubtitle, displayed, selected,
                    string(activity, R.string.cancel), dialog::dismiss, idx -> {
                        dialog.dismiss();
                        Option picked = displayed.get(idx);
                        int current = -1;
                        for (int i = 0; i < options.size(); i++) {
                            Option candidate = options.get(i);
                            if (candidate.title().equals(picked.title()) && candidate.subtitle().equals(picked.subtitle())) {
                                current = i;
                                break;
                            }
                        }
                        if (current < 0 || current == selected) return;
                        try { change.accept(current); }
                        catch (RuntimeException failure) { NativeUi.snackbar(row, string(activity, R.string.could_not_save_settings), null, null); }
                    });
            NativeUi.presentDialog(activity, dialog, box, NativeUi.DIALOG_WIDE);
        }
    }

    static LinearLayout pickerContent(Context ctx, String title, String dialogSubtitle,
            List<DropDown.Option> options, int selected, String footerLabel, Runnable close, Consumer<Integer> choose) {
        return pickerContent(ctx, title, dialogSubtitle, options, selected, Icon.DOWNLOAD, footerLabel, close, choose);
    }

    static LinearLayout pickerContent(Context ctx, String title, String dialogSubtitle,
            List<DropDown.Option> options, int selected, Icon fallbackIcon, String footerLabel, Runnable close, Consumer<Integer> choose) {
        NativeUi material = new NativeUi();
        LinearLayout box = NativeUi.dialogContainer(ctx);
        box.addView(NativeUi.dialogTitle(ctx, title, false), new LinearLayout.LayoutParams(-1, -2));
        if (!dialogSubtitle.isEmpty()) {
            TextView sub = NativeUi.dialogBody(ctx, dialogSubtitle, false);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
            subLp.topMargin = NativeUi.dp(ctx, 4);
            box.addView(sub, subLp);
        }

        ScrollView scroll = NativeUi.boundedScroll(ctx, .62f);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        int total = options.size();
        for (int i = 0; i < total; i++) {
            final int idx = i;
            DropDown.Option option = options.get(idx);
            boolean isSelected = idx == selected;

            LinearLayout item = pickerRow(ctx, option, fallbackIcon, isSelected, i, total);

            item.setOnClickListener(v -> choose.accept(idx));
            LinearLayout.LayoutParams optLp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) optLp.topMargin = NativeUi.dp(ctx, 3);
            list.addView(item, optLp);
        }
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, -2, 1);
        scrollLp.topMargin = NativeUi.dp(ctx, 16);
        box.addView(scroll, scrollLp);

        LinearLayout footer = NativeUi.dialogActions(ctx, false);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(-1, -2);
        footLp.topMargin = NativeUi.dp(ctx, 20);
        android.widget.Button cancel = material.tonalButton(ctx);
        cancel.setText(footerLabel);
        cancel.setOnClickListener(v -> close.run());
        footer.addView(cancel, new LinearLayout.LayoutParams(-2, -2));
        box.addView(footer, footLp);
        return box;
    }

    static LinearLayout pickerRow(Context ctx, DropDown.Option option, Icon fallbackIcon, boolean isSelected,
            int i, int total) {
        return pickerRow(ctx, option, fallbackIcon, isSelected, i, total, true);
    }

    static LinearLayout pickerRow(Context ctx, DropDown.Option option, Icon fallbackIcon, boolean isSelected,
            int i, int total, boolean enabled) {
        int iconSize = NativeUi.dp(ctx, 36);
        LinearLayout item = new LinearLayout(ctx);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setMinimumHeight(NativeUi.dp(ctx, 60));
        item.setPaddingRelative(NativeUi.dp(ctx, 16), NativeUi.dp(ctx, 12), NativeUi.dp(ctx, 16), NativeUi.dp(ctx, 12));
        int bgColor = !enabled ? NativeUi.disabledContainer(ctx)
                : isSelected ? NativeUi.secondaryContainer(ctx) : NativeUi.groupSurface(ctx);
        item.setBackground(NativeUi.groupedItemShape(ctx, bgColor, i, total));
        item.setSelected(enabled && isSelected);
        item.setClipToOutline(true);
        item.setContentDescription(option.title()
                + (option.subtitle().isEmpty() ? "" : ", " + option.subtitle())
                + (enabled && isSelected ? string(ctx, R.string.selected_label_text) : ""));

        if (option.icon() != null) {
            android.widget.ImageView iconView = new android.widget.ImageView(ctx);
            iconView.setImageDrawable(option.icon());
            iconView.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            iconView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconSize, iconSize);
            iconLp.setMarginEnd(NativeUi.dp(ctx, 14));
            item.addView(iconView, iconLp);
        } else if (fallbackIcon != null) {
            android.widget.FrameLayout badge = new android.widget.FrameLayout(ctx);
            badge.setBackground(NativeUi.shape(ctx,
                    !enabled ? NativeUi.disabledContainer(ctx)
                            : isSelected ? NativeUi.accent(ctx) : NativeUi.surfaceHighest(ctx), 10));
            badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            android.widget.ImageView glyph = new android.widget.ImageView(ctx);
            ChromeUiIcon drawable = new ChromeUiIcon(ctx, fallbackIcon);
            drawable.setTint(!enabled ? NativeUi.disabledContent(ctx)
                    : isSelected ? NativeUi.onAccent(ctx) : NativeUi.accent(ctx));
            glyph.setImageDrawable(drawable);
            int glyphPx = NativeUi.dp(ctx, 22);
            badge.addView(glyph, new android.widget.FrameLayout.LayoutParams(glyphPx, glyphPx, Gravity.CENTER));
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconSize, iconSize);
            iconLp.setMarginEnd(NativeUi.dp(ctx, 14));
            item.addView(badge, iconLp);
        }

        LinearLayout copy = new LinearLayout(ctx);
        copy.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(ctx);
        name.setText(option.title());
        name.setTextSize(UiMetrics.ROW_TITLE);
        name.setTextColor(!enabled ? NativeUi.disabledContent(ctx)
                : isSelected ? NativeUi.onSecondaryContainer(ctx)
                : NativeUi.color(ctx, android.R.attr.textColorPrimary));
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        copy.addView(name, new LinearLayout.LayoutParams(-1, -2));

        if (!option.subtitle().isEmpty()) {
            TextView detail = new TextView(ctx);
            detail.setText(option.subtitle());
            detail.setTextSize(UiMetrics.CAPTION);
            detail.setTextColor(!enabled ? NativeUi.disabledContent(ctx)
                    : isSelected ? NativeUi.onSecondaryContainer(ctx)
                    : NativeUi.color(ctx, android.R.attr.textColorSecondary));
            detail.setMaxLines(2);
            detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(-1, -2);
            detailLp.topMargin = NativeUi.dp(ctx, 2);
            copy.addView(detail, detailLp);
        }
        item.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        if (enabled) {
            NativeUi.selectableGrouped(item, i, total);
        } else {
            item.setEnabled(false);
            item.setFocusable(false);
        }
        android.widget.FrameLayout radio = new android.widget.FrameLayout(ctx);
        radio.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int radioSize = NativeUi.dp(ctx, 20);
        android.graphics.drawable.GradientDrawable ring = NativeUi.shape(ctx, android.graphics.Color.TRANSPARENT, 10);
        ring.setStroke(NativeUi.dp(ctx, 2), !enabled ? NativeUi.disabledContent(ctx)
                : isSelected ? NativeUi.accent(ctx) : NativeUi.outlineVariant(ctx));
        radio.setBackground(ring);
        if (enabled && isSelected) {
            View dot = new View(ctx);
            dot.setBackground(NativeUi.shape(ctx, NativeUi.accent(ctx), 5));
            int dotSize = NativeUi.dp(ctx, 10);
            radio.addView(dot, new android.widget.FrameLayout.LayoutParams(dotSize, dotSize, Gravity.CENTER));
        }
        LinearLayout.LayoutParams radioLp = new LinearLayout.LayoutParams(radioSize, radioSize);
        radioLp.setMarginStart(NativeUi.dp(ctx, 12));
        item.addView(radio, radioLp);
        return item;
    }

    Object linkToggle(Object parent, String title, String summary, Runnable open,
            BooleanSupplier value, Consumer<Boolean> change) {
        Row row = (Row) row(parent, title, summary, open);
        View divider = new View(context);
        divider.setBackgroundColor((NativeUi.color(context, android.R.attr.textColorSecondary) & 0xffffff) | 0x30000000);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(24));
        params.setMarginStart(dp(12)); params.setMarginEnd(dp(12)); row.addView(divider, params);
        bind(row, new NativeUi().toggle(context), title, value, change);
        return row;
    }
    Object toggle(Object parent, String title, String summary, BooleanSupplier value, Consumer<Boolean> change) {
        return choice(parent, title, summary, value, change, new NativeUi().toggle(context));
    }
    private Row choice(Object parent, String title, String summary, BooleanSupplier value,
            Consumer<Boolean> change, CompoundButton control) {
        Row row = (Row) row(parent, title, summary, control::toggle);
        NativeUi.makeCheckable(row, control);
        bind(row, control, title, value, change);
        return row;
    }
    private void bind(Row row, CompoundButton control, String title, BooleanSupplier value, Consumer<Boolean> change) {
        row.control = control; row.value = value;
        control.setContentDescription(title); row.checked(value.getAsBoolean());
        control.setOnCheckedChangeListener((button, checked) -> {
            if (row.syncing) return;
            try { change.accept(checked); }
            catch (RuntimeException failure) { NativeUi.snackbar(row, string(activity, R.string.could_not_save_settings), null, null); }
            finally { row.checked(value.getAsBoolean()); }
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.setMarginStart(dp(8)); row.addView(control, params);
        choices.add(row);
    }

    private TextView label(String value, int size, int color) {
        TextView label = new TextView(context); label.setText(value);
        label.setTextSize(size); label.setTextColor(color);
        return label;
    }
    private final class Row extends LinearLayout {
        final TextView titleView;
        final TextView description;
        CompoundButton control;
        BooleanSupplier value;
        boolean syncing;
        Row(String title, String summary) {
            super(context); setOrientation(HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(UiMetrics.ROW_HEIGHT)); setPaddingRelative(dp(UiMetrics.ROW_HORIZONTAL), dp(UiMetrics.ROW_VERTICAL), dp(UiMetrics.ROW_HORIZONTAL), dp(UiMetrics.ROW_VERTICAL));
            setClipToOutline(true);
            LinearLayout labels = new LinearLayout(context); labels.setOrientation(VERTICAL);
            titleView = label(title, 16, NativeUi.color(context, android.R.attr.textColorPrimary));
            titleView.setTextColor(NativeUi.enabledColors(NativeUi.color(context, android.R.attr.textColorPrimary)));
            labels.addView(titleView, new LayoutParams(-1, -2));
            description = label("", 14, NativeUi.color(context, android.R.attr.textColorSecondary));
            description.setTextColor(NativeUi.enabledColors(NativeUi.color(context, android.R.attr.textColorSecondary)));
            description.setPadding(0, dp(4), 0, 0); labels.addView(description, new LayoutParams(-1, -2));
            addView(labels, new LayoutParams(0, -2, 1)); summary(summary);
        }
        void summary(String value) {
            if (!android.text.TextUtils.equals(description.getText(), value)) description.setText(value);
            description.setVisibility(value == null || value.isEmpty() ? GONE : VISIBLE);
        }
        void checked(boolean value) {
            if (control == null) return;
            syncing = true;
            try { control.setChecked(value); }
            finally { syncing = false; }
        }
        void enabled(boolean enabled) {
            setEnabled(enabled);
            titleView.setEnabled(enabled);
            description.setEnabled(enabled);
            if (control != null) control.setEnabled(enabled);
        }
    }
    private static final class Group extends LinearLayout {
        Group(Context context) { super(context); setOrientation(VERTICAL); }
        void append(View row) {
            LayoutParams params = new LayoutParams(-1, -2);
            addView(row, params);
            restyle();
        }
        void restyle() {
            List<View> visible = new ArrayList<>();
            for (int i = 0; i < getChildCount(); i++) if (getChildAt(i).getVisibility() != View.GONE) visible.add(getChildAt(i));
            for (int i = 0; i < visible.size(); i++) {
                View row = visible.get(i);
                LayoutParams params = (LayoutParams) row.getLayoutParams();
                params.topMargin = NativeUi.dp(getContext(), i == 0 ? 0 : 2);
                row.setLayoutParams(params);
                row.setBackground(NativeUi.groupedItemShape(
                        getContext(), NativeUi.groupSurface(getContext()), i, visible.size()));
                if (row.isClickable()) NativeUi.selectableGrouped(row, i, visible.size());
            }
        }
    }
}
