// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;



import io.github.chromix.adblock.AdBlockRuleText;
import io.github.chromix.core.DiagnosticMessages;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Custom AdBlock filter rules and site-exception multi-select editor page. */
final class AdBlockListPage {
    final View layout;
    private final NativeScriptUi ui;
    private final ChromeSettingsPages.Page page;
    private final boolean sites;
    private final String field, item;
    private final android.widget.ListView list;
    private final TextView count;
    private final Button add, selectAll, removeSelected, cancelSelection;
    private AdBlockRuleText rows = new AdBlockRuleText("");
    private java.util.BitSet deleted = new java.util.BitSet();
    private final java.util.BitSet selected = new java.util.BitSet();
    private boolean selecting;
    private String expected;

    AdBlockListPage(NativeScriptUi ui, ChromeSettingsPages.Page page, boolean sites) {
        this.ui = ui;
        this.page = page;
        this.sites = sites;
        field = sites ? "disabledSites" : "customRules";
        item = sites ? string(page.activity, R.string.site) : string(page.activity, R.string.rule);
        Context context = NativeUi.settingsContext(page.activity);
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(NativeUi.surface(context));
        NativeUi.focusPageOnAttach(column);

        LinearLayout bar = ui.actions(column);
        count = ui.secondary(bar, "");
        count.setMaxLines(2);
        count.setAccessibilityHeading(true);
        count.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        add = ui.iconAction(bar, Icon.ADD, ModuleStrings.forHost(page.activity).getString(R.string.item_add, item), () -> edit(-1));
        selectAll = ui.iconAction(bar, Icon.SELECT_ALL, string(page.activity, R.string.select_all), () -> {
            int active = rows.size() - deleted.cardinality();
            if (selected.cardinality() == active) selected.clear();
            else { selected.set(0, rows.size()); selected.andNot(deleted); }
            notifyRows();
        });
        removeSelected = ui.iconAction(bar, Icon.DELETE, ModuleStrings.forHost(page.activity).getString(R.string.item_delete_selected, item), this::deleteSelected);
        cancelSelection = ui.iconAction(bar, Icon.CLOSE, string(page.activity, R.string.leave_selection_mode), () -> setSelecting(false));

        TextView empty = ui.secondary(column, sites
                ? string(page.activity, R.string.no_site_exceptions_tap_to_allow_a_domain)
                : string(page.activity, R.string.no_custom_rules_tap_to_add_a_filter));
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(NativeUi.dp(context, 24), NativeUi.dp(context, 32),
                NativeUi.dp(context, 24), NativeUi.dp(context, 32));
        empty.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1));

        list = new android.widget.ListView(context);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        list.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        column.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        list.setEmptyView(empty);
        list.setAdapter(new android.widget.BaseAdapter() {
            @Override public int getCount() { return rows.size(); }
            @Override public String getItem(int index) { return rows.get(index); }
            @Override public long getItemId(int index) { return index; }
            @Override public View getView(int index, View recycled, ViewGroup parent) {
                RuleRow row = recycled == null ? new RuleRow(parent.getContext()) : (RuleRow) recycled;
                row.bind(index, rows.size());
                return row;
            }
        });
        layout = NativeScriptUi.settingsFrame(context, column, (left, right) -> {
            bar.setPadding(left, NativeUi.dp(context, 4), right, NativeUi.dp(context, 6));
            list.setPadding(left, 0, right, 0);
        });
        page.refresh = this::refresh;
        page.close = () -> { if (selecting) setSelecting(false); else page.finish(); };
        refresh();
        list.setSelectionFromTop(page.args.getInt("first"), page.args.getInt("offset"));
        page.saveState = () -> {
            page.args.putInt("first", list.getFirstVisiblePosition());
            page.args.putInt("offset", list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop());
        };
    }

    private final class RuleRow extends LinearLayout {
        final LinearLayout card;
        final android.widget.CheckBox checkbox;
        final TextView label;
        final Button action;
        int index;

        RuleRow(Context context) {
            super(context);
            setOrientation(VERTICAL);
            setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, -2));
            card = new LinearLayout(context);
            card.setOrientation(HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setMinimumHeight(NativeUi.dp(context, 56));
            card.setPaddingRelative(NativeUi.dp(context, 12), NativeUi.dp(context, 6),
                    NativeUi.dp(context, 6), NativeUi.dp(context, 6));
            card.setClipToOutline(true);
            addView(card, new LinearLayout.LayoutParams(-1, -2));

            checkbox = new android.widget.CheckBox(context);
            checkbox.setButtonTintList(new android.content.res.ColorStateList(new int[][]{
                    {android.R.attr.state_checked}, {}}, new int[]{NativeUi.accent(context),
                    NativeUi.color(context, android.R.attr.textColorSecondary)}));
            checkbox.setMinHeight(NativeUi.dp(context, 48));
            card.addView(checkbox, new LinearLayout.LayoutParams(NativeUi.dp(context, 48), NativeUi.dp(context, 48)));
            checkbox.setOnClickListener(v -> select(index));
            label = new TextView(context);
            label.setTextSize(UiMetrics.ROW_TITLE);
            label.setTextColor(NativeUi.color(context, android.R.attr.textColorPrimary));
            label.setGravity(Gravity.CENTER_VERTICAL);
            label.setMinimumHeight(NativeUi.dp(context, 48));
            int pad = NativeUi.dp(context, 6);
            label.setPaddingRelative(pad, pad, pad, pad);
            label.setMaxLines(3); label.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            card.setOnClickListener(v -> {
                if (deleted.get(index)) return;
                if (selecting) select(index); else edit(index);
            });
            card.setOnLongClickListener(v -> {
                if (deleted.get(index)) return false;
                selected.set(index);
                setSelecting(true);
                return true;
            });
            action = ui.iconAction(card, Icon.DELETE, ModuleStrings.forHost(page.activity).getString(R.string.item_delete, item), () -> toggle(index));
        }

        void bind(int position, int total) {
            index = position;
            Context ctx = getContext();
            setPaddingRelative(0, position == 0 ? NativeUi.dp(ctx, 2) : 0,
                    0, position == total - 1 ? NativeUi.dp(ctx, 16) : NativeUi.dp(ctx, 2));
            card.setBackground(NativeUi.groupedItemShape(ctx, NativeUi.groupSurface(ctx), position, total));
            NativeUi.selectable(card, position == 0 || position == total - 1 ? 20 : 5);
            boolean removed = deleted.get(index);
            String value = rows.get(index), command = removed ? string(page.activity, R.string.undo_label) : string(page.activity, R.string.delete);
            label.setText(value);
            int strike = android.graphics.Paint.STRIKE_THRU_TEXT_FLAG;
            label.setPaintFlags(removed ? label.getPaintFlags() | strike : label.getPaintFlags() & ~strike);
            label.setAlpha(removed ? .55f : 1f);
            card.setClickable(!removed);
            card.setLongClickable(!removed);
            label.setContentDescription(removed ? string(page.activity, R.string.deleted) + value : value);
            checkbox.setVisibility(!selecting ? View.GONE : removed ? View.INVISIBLE : View.VISIBLE);
            checkbox.setEnabled(!removed);
            checkbox.setChecked(selected.get(index));
            checkbox.setContentDescription(ModuleStrings.forHost(page.activity).getString(R.string.item_select, item) + " " + value);
            action.setVisibility(selecting ? View.GONE : View.VISIBLE);
            NativeUi.centeredIcon(action, removed ? Icon.UNDO : Icon.DELETE);
            action.setContentDescription(command + " " + value);
            action.setTooltipText(command);
        }
    }

    private void refresh() {
        Object value = ui.adblockConfig().opt(field);
        if (value.toString().equals(expected)) return;
        String text = sites ? TextUtils.join("\n", hostStrings((JSONArray) value)) : value.toString();
        rows = new AdBlockRuleText(text);
        deleted.clear();
        selected.clear();
        expected = value.toString();
        setSelecting(false);
    }

    private List<String> hostStrings(JSONArray hosts) {
        List<String> result = new ArrayList<>(hosts.length());
        for (int i = 0; i < hosts.length(); i++) result.add(hosts.optString(i));
        return result;
    }

    private void notifyRows() {
        int size = rows.size() - deleted.cardinality();
        count.setText(selecting ? string(page.activity, R.string.selected) + selected.cardinality() + " / " + size
                : size == 0 ? (sites ? string(page.activity, R.string.no_site_exceptions) : string(page.activity, R.string.no_custom_rules))
                : sites ? size + string(page.activity, R.string.sites_label) : size + string(page.activity, R.string.entries));
        add.setVisibility(selecting ? View.GONE : View.VISIBLE);
        selectAll.setVisibility(selecting ? View.VISIBLE : View.GONE);
        removeSelected.setVisibility(selecting ? View.VISIBLE : View.GONE);
        cancelSelection.setVisibility(selecting ? View.VISIBLE : View.GONE);
        String selectionAction = size > 0 && selected.cardinality() == size ? string(page.activity, R.string.clear_selection) : string(page.activity, R.string.select_all);
        NativeUi.centeredIcon(selectAll, size > 0 && selected.cardinality() == size ? Icon.DESELECT_ALL : Icon.SELECT_ALL);
        selectAll.setContentDescription(selectionAction);
        selectAll.setTooltipText(selectionAction);
        removeSelected.setEnabled(!selected.isEmpty());
        removeSelected.setContentDescription(string(page.activity, R.string.delete_selected_label) + selected.cardinality() + (sites ? string(page.activity, R.string.sites_label) : string(page.activity, R.string.rules_label)));
        ((android.widget.BaseAdapter) list.getAdapter()).notifyDataSetChanged();
    }

    private void setSelecting(boolean value) {
        selecting = value;
        if (!value) selected.clear();
        page.interceptBack = value;
        if (!value) page.unregisterBack();
        else if (page.active) page.guardBack();
        notifyRows();
    }

    private void select(int index) {
        if (!selecting || deleted.get(index)) return;
        selected.flip(index);
        notifyRows();
    }

    private void deleteSelected() {
        if (selected.isEmpty()) return;
        java.util.BitSet next = (java.util.BitSet) deleted.clone();
        next.or(selected);
        try {
            save(rows, next, expected);
            setSelecting(false);
        } catch (Exception failure) {
            showSaveFailure(failure);
        }
    }

    private void toggle(int index) {
        java.util.BitSet next = (java.util.BitSet) deleted.clone();
        next.flip(index);
        try { save(rows, next, expected); }
        catch (Exception failure) { showSaveFailure(failure); }
    }

    private String errorMessage(Exception failure) {
        return DiagnosticMessages.display(ModuleStrings.forHost(page.activity), failure.getMessage());
    }

    private void showSaveFailure(Exception failure) {
        refresh();
        ui.fileError(page.activity, string(page.activity, R.string.could_not_save), errorMessage(failure));
    }

    private void edit(int index) {
        String snapshot = expected;
        String title = ModuleStrings.forHost(page.activity).getString(index < 0 ? R.string.item_add : R.string.item_edit, item);
        Activity activity = page.activity;
        Dialog dialog = ui.dialog(activity, title, false);
        dialog.setCanceledOnTouchOutside(false);
        Context ctx = dialog.getContext();
        LinearLayout box = NativeUi.dialogContainer(ctx);
        box.addView(NativeUi.dialogTitle(ctx, title, false), new LinearLayout.LayoutParams(-1, -2));

        TextView subtitle = NativeUi.dialogBody(ctx, sites
                ? string(page.activity, R.string.adding_an_exception_turns_off_ad_blocking_for)
                : string(page.activity, R.string.supports_adblock_rust_network_and_cosmetic_filters), false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = NativeUi.dp(ctx, 4);
        box.addView(subtitle, subLp);

        final NativeUi.OutlinedField[] fieldRef = new NativeUi.OutlinedField[1];
        NativeUi.OutlinedField field = ui.material.outlinedField(
                ctx,
                sites ? string(page.activity, R.string.domains_one_per_line) : string(page.activity, R.string.filter_rules_one_per_line),
                sites ? "example.com" : "||ads.example^",
                sites ? string(page.activity, R.string.paste_one_or_more_domains_duplicates_are_removed) : string(page.activity, R.string.start_an_exception_with_or_a_comment_with),
                true,
                string(page.activity, R.string.paste),
                () -> NativeUi.pasteToField(activity, fieldRef[0], index < 0));
        fieldRef[0] = field;
        field.setMultiline(3, 8);
        EditText input = field.input;
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (index >= 0) input.setText(rows.get(index));
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(-1, -2);
        inLp.topMargin = NativeUi.dp(ctx, 16);
        box.addView(field.root, inLp);

        LinearLayout buttons = ui.actions(box);
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        ((LinearLayout.LayoutParams) buttons.getLayoutParams()).topMargin = NativeUi.dp(ctx, 20);
        Button cancel = ui.material.tonalButton(ctx); cancel.setText(string(page.activity, R.string.cancel));
        cancel.setOnClickListener(v -> { ui.hideKeyboard(input); dialog.dismiss(); });
        buttons.addView(cancel, new LinearLayout.LayoutParams(-2, -2));
        Button saveBtn = ui.material.button(ctx, true); saveBtn.setText(index < 0 ? string(page.activity, R.string.add) : string(page.activity, R.string.save));
        saveBtn.setOnClickListener(v -> {
            try {
                String value = input.getText().toString();
                if (value.trim().isEmpty()) throw new IllegalArgumentException(ModuleStrings.forHost(page.activity).getString(R.string.item_enter, item));
                if (sites) value = normalizeHosts(value, index);
                AdBlockRuleText next = new AdBlockRuleText(rows.change(index, value));
                java.util.BitSet marks = rows.remapDeleted(deleted, index, next);
                // A continuation can join adjacent rows. Apply the edit to the active text
                // if the row boundaries changed, so a deleted rule cannot reappear.
                if (marks.cardinality() != deleted.cardinality()) {
                    int activeIndex = index < 0 ? -1 : index - deleted.get(0, index).cardinality();
                    AdBlockRuleText active = new AdBlockRuleText(rows.excluding(deleted));
                    next = new AdBlockRuleText(active.change(activeIndex, value));
                    marks.clear();
                }
                save(next, marks, snapshot);
                ui.hideKeyboard(input); dialog.dismiss();
                NativeUi.snackbar(layout, ModuleStrings.forHost(page.activity).getString(index < 0 ? R.string.item_added : R.string.item_saved, item), null, null);
            } catch (Exception failure) {
                field.setError(errorMessage(failure));
                input.requestFocus();
            }
        });
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(-2, -2);
        saveLp.setMarginStart(NativeUi.dp(ctx, 8));
        buttons.addView(saveBtn, saveLp);
        NativeUi.presentDialog(activity, dialog, box, NativeUi.DIALOG_WIDE);
    }

    private String normalizeHosts(String value, int index) {
        java.util.Set<String> seen = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (int i = 0; i < rows.size(); i++)
            if (i != index && !deleted.get(i)) seen.add(rows.get(i));
        List<String> result = new ArrayList<>();
        for (String line : value.split("\\R")) {
            String host = line.trim().toLowerCase(Locale.ROOT);
            if (!host.isEmpty() && seen.add(host)) result.add(host);
        }
        return String.join("\n", result);
    }

    private void save(AdBlockRuleText next, java.util.BitSet marks, String snapshot) throws Exception {
        JSONObject latest = ui.adblockConfig();
        if (!snapshot.equals(latest.opt(field).toString())) {
            refresh();
            throw new IllegalStateException(string(page.activity, R.string.the_list_changed_reopen_it_to_edit));
        }
        String text = next.excluding(marks);
        Object value = text;
        if (sites) {
            JSONArray hosts = new JSONArray();
            for (String host : text.split("\n")) if (!host.isEmpty()) hosts.put(host);
            value = hosts;
        }
        ui.adblock.save(field, value, latest.toString());
        expected = value.toString();
        rows = next;
        deleted = marks;
        notifyRows();
    }
}
