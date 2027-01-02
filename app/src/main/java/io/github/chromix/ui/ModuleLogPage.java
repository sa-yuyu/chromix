// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.core.RemoteUrls;
import io.github.chromix.core.DiagnosticMessages;
import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;
import io.github.chromix.core.ModuleLog.Filter;
import io.github.chromix.core.ModuleLog.Scope;
import io.github.chromix.ui.LogPageScope.Chip;

import io.github.chromix.core.ModuleLog;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Structured module log UI with compact M3 header, day-grouped Expressive list, and selectable detail blocks. */
public final class ModuleLogPage extends LinearLayout {
    private static final int PAGE_SIZE = 100;
    private static final int MAX_COPY_CHARS = 128 * 1024;
    private final LogPageScope boundary;
    private final List<Chip> options;
    private String selectedScript;
    private String selectedName;
    private String resourceType;
    private final Button typeChip;

    final View root;
    private final ChromeSettingsPages.Page page;
    private final Activity activity;
    private final NativeUi material;
    private final ModuleLog log;
    private final Consumer<Filter> exportAction;
    private final Runnable reportAction;
    private final Consumer<String> allowRuleAction;
    private final TextView search;
    private final Button[] chips;
    private final Button sourceChip;
    private final CompoundButton record;
    private final Button more, loadMoreBtn;
    private final TextView storage, empty;
    private final ListView list;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat timeOnly = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
    private final SimpleDateFormat fullDay = new SimpleDateFormat("yyyy/M/d", Locale.getDefault());
    private final Rows adapter = new Rows();
    private List<ModuleLog.Entry> rows = Collections.emptyList();
    private String[] dayKeys = new String[0];
    private ModuleLog.Source sourceFilter;
    private int chipFilter;
    private int pageLimit = PAGE_SIZE;
    private boolean hasMore;
    private String lastQuery = "";
    private long revision = -1, expanded;
    private boolean syncing;
    private final AtomicBoolean queued = new AtomicBoolean();
    private final Runnable redraw = () -> { queued.set(false); refresh(false); };
    private final Runnable changed = () -> {
        if (queued.compareAndSet(false, true)) main.post(redraw);
    };

    ModuleLogPage(ChromeSettingsPages.Page page, NativeUi material, ModuleLog log,
                  Consumer<Filter> exportAction, Runnable reportAction, Consumer<String> allowRuleAction) {
        super(NativeUi.settingsContext(page.activity));
        this.page = page;
        this.activity = page.activity;
        this.material = material;
        this.log = log;
        Scope scope = Scope.valueOf(page.args.getString("scope", "MODULE"));
        boundary = new LogPageScope(scope, page.args.getString("script_id", ""));
        selectedScript = page.args.getString("log_script_filter", "");
        selectedName = page.args.getString("log_script_label", "");
        resourceType = page.args.getString("log_resource", "");
        options = boundary.chips();
        chips = new Button[options.size()];
        this.exportAction = exportAction;
        this.reportAction = reportAction;
        this.allowRuleAction = allowRuleAction;
        Context context = getContext();
        setOrientation(VERTICAL);
        setBackgroundColor(NativeUi.surface(context));
        setFocusableInTouchMode(true);
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);

        LinearLayout top = new LinearLayout(context);
        top.setOrientation(VERTICAL);
        addView(top, new LayoutParams(-1, -2));

        // 1. Search bar
        search = ListUi.search(top, material.manualSearchInput(context),
                string(page.activity, switch (scope) {
                    case MODULE -> R.string.log_search_module;
                    case NETWORK -> R.string.log_search_network;
                    case SCRIPT -> R.string.log_search_scripts;
                }),
                page.args.getString("query", ""));
        lastQuery = search.getText().toString();

        // 2. Scrollable M3 Filter Chips (levels/kinds + source dropdown chip)
        LinearLayout filters = new LinearLayout(context);
        filters.setGravity(Gravity.CENTER_VERTICAL);
        filters.setPadding(0, dp(4), 0, 0);
        top.addView(filters, new LayoutParams(-1, -2));
        LinearLayout chipRow = ListUi.filters(filters, 0, 0);
        chipFilter = page.args.getInt("chip", 0);
        if (chipFilter < 0 || chipFilter >= chips.length) chipFilter = 0;
        for (int i = 0; i < chips.length; i++) {
            final int idx = i;
            Button chip = ListUi.chip(chipRow, material);
            chip.setOnClickListener(v -> {
                if (chipFilter == idx) return;
                chipFilter = idx;
                filterChanged();
            });
            chips[i] = chip;
        }
        typeChip = scope == Scope.NETWORK ? ListUi.chip(chipRow, material) : null;
        if (typeChip != null) typeChip.setOnClickListener(v -> showResourcePicker());

        int selection = page.args.getInt("source");
        ModuleLog.Source[] allSources = ModuleLog.Source.values();
        if (selection < 0 || selection > allSources.length) selection = 0;
        sourceFilter = selection == 0 ? null : allSources[selection - 1];

        sourceChip = ListUi.chip(filters, material);
        sourceChip.setSingleLine(true);
        sourceChip.setEllipsize(TextUtils.TruncateAt.END);
        filters.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) sourceChip.setMaxWidth((r - l) / 2);
        });
        if (boundary.singleScript()) sourceChip.setVisibility(GONE);
        sourceChip.setOnClickListener(v -> showSourcePicker());

        // Keep recording visible; destructive and export actions live in the overflow.
        LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(2), 0, 0, dp(2));
        top.addView(bar, new LayoutParams(-1, -2));

        LinearLayout recWrap = new LinearLayout(context);
        recWrap.setOrientation(HORIZONTAL);
        recWrap.setGravity(Gravity.CENTER_VERTICAL);
        recWrap.setMinimumHeight(dp(48));
        recWrap.setPaddingRelative(dp(6), 0, dp(4), 0);
        NativeUi.selectable(recWrap, 12);
        TextView recLabel = label(14, true);
        recLabel.setText(string(page.activity, boundary.toggleLabel()));
        recWrap.addView(recLabel, new LayoutParams(0, -2, 1));

        record = material.toggle(context);
        record.setText("");
        record.setContentDescription(string(page.activity, boundary.toggleLabel()));
        record.setMinHeight(dp(48));
        record.setChecked(log.enabled(boundary.scope()));
        NativeUi.makeCheckable(recWrap, record);
        LayoutParams recSwitchLp = new LayoutParams(-2, -2);
        recSwitchLp.setMarginStart(dp(10));
        recWrap.addView(record, recSwitchLp);
        recWrap.setOnClickListener(v -> record.toggle());
        bar.addView(recWrap, new LayoutParams(0, -2, 1));
        more = material.iconButton(context);
        more.setContentDescription(string(activity, R.string.log_actions));
        more.setTooltipText(more.getContentDescription());
        NativeUi.centeredIcon(more, Icon.MORE);
        more.setOnClickListener(v -> showActions());
        bar.addView(more, new LayoutParams(dp(48), dp(48)));

        storage = label(13, false);
        storage.setTextColor(NativeUi.warning(context));
        storage.setPadding(dp(2), dp(2), dp(2), dp(4));
        top.addView(storage, new LayoutParams(-1, -2));

        empty = ListUi.empty(this);
        list = ListUi.list(context);
        FrameLayout footer = new FrameLayout(context);
        footer.setPadding(0, dp(8), 0, dp(16));
        loadMoreBtn = material.outlinedButton(context);
        loadMoreBtn.setText(string(page.activity, R.string.load_more_entries));
        loadMoreBtn.setOnClickListener(v -> {
            pageLimit += PAGE_SIZE;
            refresh(true);
        });
        footer.addView(loadMoreBtn, new FrameLayout.LayoutParams(-1, -2));
        list.addFooterView(footer, null, false);

        addView(list, new LayoutParams(-1, 0, 1));
        list.setEmptyView(empty);
        list.setAdapter(adapter);

        root = NativeScriptUi.settingsFrame(context, this, (left, right) -> {
            top.setPadding(left, 0, right, 0);
            list.setPadding(left, 0, right, 0);
        });

        expanded = page.args.getLong("expanded");

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                pageLimit = PAGE_SIZE;
                refresh(true);
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        record.setOnCheckedChangeListener((button, checked) -> {
            if (!syncing) log.enabled(boundary.scope(), checked);
        });
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= rows.size()) return;
            expanded = expanded == id ? 0 : id;
            adapter.notifyDataSetChanged();
        });

        list.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= rows.size()) return false;
            copyText(string(activity, R.string.log_details), detailsForCopy(rows.get(position)));
            return true;
        });

        page.refresh = () -> refresh(true);
        page.saveState = () -> {
            page.args.putInt("source", sourceFilter == null ? 0 : sourceFilter.ordinal() + 1);
            page.args.putInt("chip", chipFilter);
            page.args.putString("log_script_filter", selectedScript);
            page.args.putString("log_script_label", selectedName);
            page.args.putString("log_resource", resourceType);
            page.args.putString("query", search.getText().toString());
            page.args.putLong("expanded", expanded);
        };
        refresh(true);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        log.observe(changed);
        refresh(false);
    }

    @Override protected void onDetachedFromWindow() {
        log.removeObserver(changed);
        main.removeCallbacks(redraw);
        queued.set(false);
        super.onDetachedFromWindow();
    }

    private void filterChanged() {
        pageLimit = PAGE_SIZE;
        expanded = 0;
        refresh(true);
        scrollToTop();
    }

    private Filter filter(Chip chip, String keyword) {
        return boundary.filter(chip, selectedScript, sourceFilter, resourceType, keyword);
    }

    private Filter selection() {
        return filter(options.get(chipFilter), search.getText().toString());
    }

    private void showSourcePicker() {
        if (boundary.scope() == Scope.SCRIPT) {
            Map<String, String> scripts = new LinkedHashMap<>();
            scripts.put("", string(activity, R.string.log_all_scripts));
            for (ModuleLog.Entry entry : log.query(boundary.all(), 0, Integer.MAX_VALUE)) {
                if (!entry.scriptId().isEmpty()) scripts.putIfAbsent(entry.scriptId(), entry.title());
            }
            showPicker(R.string.log_filter_script, scripts, selectedScript, id -> {
                selectedScript = id;
                selectedName = scripts.get(id);
            });
            return;
        }
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("", string(activity, R.string.all_sources));
        for (ModuleLog.Source source : ModuleLog.Source.values()) {
            if (boundary.scope() == Scope.NETWORK && source != ModuleLog.Source.ADBLOCK
                    && source != ModuleLog.Source.SCRIPT) continue;
            sources.put(source.name(), sourceLabel(source));
        }
        showPicker(R.string.filter_by_source, sources, sourceFilter == null ? "" : sourceFilter.name(),
                key -> sourceFilter = key.isEmpty() ? null : ModuleLog.Source.valueOf(key));
    }

    private void showResourcePicker() {
        Map<String, String> types = new LinkedHashMap<>();
        types.put("", string(activity, R.string.log_all_types));
        for (ModuleLog.Entry entry : log.query(boundary.all(), 0, Integer.MAX_VALUE)) {
            String type = entry.resourceType();
            if (!type.isEmpty()) types.put(type, type);
        }
        showPicker(R.string.log_resource_type, types, resourceType, value -> resourceType = value);
    }

    private void showPicker(int title, Map<String, String> choices, String selected, Consumer<String> apply) {
        Dialog dialog = page.dialog(string(activity, title));
        List<String> keys = new ArrayList<>(choices.keySet());
        List<NativePreferences.DropDown.Option> rows = new ArrayList<>();
        for (String key : keys) {
            String name = choices.get(key);
            rows.add(new NativePreferences.DropDown.Option(name, "", null));
        }
        LinearLayout box = NativePreferences.pickerContent(dialog.getContext(),
                string(activity, title), "", rows, Math.max(0, keys.indexOf(selected)), null,
                string(activity, R.string.cancel), dialog::dismiss, idx -> {
                    dialog.dismiss();
                    apply.accept(keys.get(idx));
                    filterChanged();
                });
        NativeUi.presentDialog(activity, dialog, box, NativeUi.DIALOG_COMPACT);
    }

    private void refresh(boolean force) {
        syncing = true;
        try { record.setChecked(log.enabled(boundary.scope())); }
        finally { syncing = false; }

        String problem = display(log.storageProblem());
        storage.setText(problem);
        storage.setVisibility(problem.isEmpty() ? GONE : VISIBLE);

        String q = search.getText().toString();
        long next = log.revision();
        if (force || revision != next || !q.equals(lastQuery)) {
            int first = list.getFirstVisiblePosition();
            int offset = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
            long anchor = first >= 0 && first < rows.size() && (first > 0 || offset < 0) ? rows.get(first).id() : 0;

            Filter base = filter(Chip.ALL, "");
            List<ModuleLog.Entry> entries = log.query(base, 0, Integer.MAX_VALUE);
            updateChips(entries);
            Filter current = selection();
            List<ModuleLog.Entry> fetched = current.equals(base)
                    ? entries : log.query(current, 0, pageLimit + 1);
            hasMore = fetched.size() > pageLimit;
            rows = hasMore ? fetched.subList(0, pageLimit) : fetched;
            dayKeys = computeDayKeys(rows);
            revision = next;
            lastQuery = q;
            loadMoreBtn.setVisibility(hasMore ? VISIBLE : GONE);
            adapter.notifyDataSetChanged();
            if (!force && anchor != 0) list.setSelectionFromTop(Math.max(0, positionOf(anchor)), offset);
            else if (!force && !rows.isEmpty()) list.setSelectionFromTop(0, 0);
        }
        more.setEnabled(!rows.isEmpty() || log.count(boundary.all()) > 0);
        if (rows.isEmpty()) {
            empty.setText(string(activity, selection().equals(boundary.all())
                    ? R.string.no_log_entries : R.string.no_matching_entries));
        }
    }

    private String[] computeDayKeys(List<ModuleLog.Entry> items) {
        String[] keys = new String[items.size()];
        Calendar cal = Calendar.getInstance();
        String todayKey = fullDay.format(cal.getTime());
        cal.add(Calendar.DAY_OF_YEAR, -1);
        String yesterdayKey = fullDay.format(cal.getTime());
        for (int i = 0; i < items.size(); i++) {
            long t = items.get(i).time();
            if (t <= 0) {
                keys[i] = string(page.activity, R.string.earlier);
                continue;
            }
            String day = fullDay.format(new Date(t));
            keys[i] = todayKey.equals(day) ? string(page.activity, R.string.today) : yesterdayKey.equals(day) ? string(page.activity, R.string.yesterday) : day;
        }
        return keys;
    }

    private String sourceLabel(ModuleLog.Source source) {
        return string(page.activity, switch (source) {
            case NATIVE -> R.string.log_native_bridge;
            case MODULE -> R.string.module;
            case SCRIPT -> boundary.scope() == Scope.NETWORK ? R.string.log_gm_requests : R.string.userscripts;
            case ADBLOCK -> R.string.adblock;
        });
    }

    /** Maps a log level to its singular display label string resource. */
    public static int levelLabelRes(ModuleLog.Level level) {
        return switch (level) {
            case INFO -> R.string.log_info;
            case DEBUG -> R.string.log_debug;
            case WARN -> R.string.log_warn;
            case ERROR -> R.string.log_error;
        };
    }

    private String levelLabel(ModuleLog.Level level) {
        return string(page.activity, levelLabelRes(level));
    }

    private void updateChips(List<ModuleLog.Entry> entries) {
        int[] counts = new int[chips.length];
        for (ModuleLog.Entry entry : entries) {
            for (int i = 0; i < chips.length; i++) {
                if (options.get(i).matches(entry)) counts[i]++;
            }
        }
        for (int i = 0; i < chips.length; i++) {
            Chip option = options.get(i);
            chips[i].setVisibility(option == Chip.DEBUG && counts[i] == 0 && i != chipFilter ? GONE : VISIBLE);
            String label = string(activity, option.label);
            NativeUi.styleFilterChip(chips[i], i == chipFilter, label + (counts[i] > 0 || i == 0 ? " " + counts[i] : ""));
        }
        if (typeChip != null) {
            NativeUi.styleFilterChip(typeChip, !resourceType.isEmpty(),
                    (resourceType.isEmpty() ? string(activity, R.string.log_resource_type) : resourceType) + " ▾");
        }
        boolean script = boundary.scope() == Scope.SCRIPT;
        boolean active = script ? !selectedScript.isEmpty() : sourceFilter != null;
        String srcLabel = active ? (script ? selectedName : sourceLabel(sourceFilter)) + " ▾"
                : string(activity, script ? R.string.log_script_chip : R.string.source_label);
        NativeUi.styleFilterChip(sourceChip, active, srcLabel);
        sourceChip.setContentDescription(string(activity, script ? R.string.log_filter_script : R.string.filter_log_by_source)
                + " " + srcLabel);
    }

    private void scrollToTop() {
        if (list != null) list.setSelection(0);
    }

    private int positionOf(long id) {
        if (id != 0) for (int i = 0; i < rows.size(); i++) if (rows.get(i).id() == id) return i;
        return -1;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private TextView label(int size, boolean primary) {
        return ListUi.label(getContext(), size, primary);
    }

    private void copyText(String label, String text) {
        if (text.length() > MAX_COPY_CHARS) {
            NativeUi.snackbar(this, string(activity, R.string.log_clipboard_limit), null, null);
            return;
        }
        try {
            NativeUi.copyText(getContext(), this, label, text, string(activity, R.string.copied) + label);
        } catch (RuntimeException unavailable) {
            NativeUi.snackbar(this, string(activity, R.string.log_copy_failed), null, null);
        }
    }

    private String detailsForCopy(ModuleLog.Entry entry) {
        StringBuilder text = new StringBuilder();
        if (entry.time() > 0) {
            Date time = new Date(entry.time());
            text.append(fullDay.format(time)).append(' ').append(timeOnly.format(time)).append(' ');
        }
        text.append('[').append(levelLabel(entry.level())).append("][").append(sourceLabel(entry.source()))
                .append("] ").append(title(entry));
        if (!entry.status().isEmpty()) text.append(" (").append(display(entry.status())).append(')');
        if (entry.count() > 1) text.append(" ×").append(entry.count());
        if (!entry.context().isEmpty()) text.append('\n').append(entry.context());
        if (!entry.rule().isEmpty()) text.append(string(activity, R.string.matching_rule)).append(entry.rule());
        if (!entry.details().isEmpty()) text.append('\n').append(entry.displayDetails(ModuleStrings.forHost(getContext())));
        return text.toString();
    }

    private void copyEntries(Filter filter) {
        StringBuilder text = new StringBuilder();
        for (ModuleLog.Entry entry : log.query(filter, 0, Integer.MAX_VALUE)) {
            if (text.length() > 0) text.append("\n\n");
            text.append(detailsForCopy(entry));
            if (text.length() > MAX_COPY_CHARS) break;
        }
        if (text.length() > 0) copyText(string(activity, R.string.log_details), text.toString());
    }

    private void showActions() {
        AnchoredMenu menu = new AnchoredMenu(more);
        Filter selection = selection();
        Filter all = boundary.all();
        boolean filtered = !selection.equals(all);
        if (log.count(selection) > 0) {
            menu.add(Icon.SELECT_ALL, string(activity, filtered ? R.string.log_copy_matches : R.string.log_copy_all),
                    false, () -> copyEntries(selection));
            if (filtered && exportAction != null) {
                menu.add(Icon.EXPORT, string(activity, R.string.log_export_matches), false, () -> exportAction.accept(selection));
            }
        }
        if (exportAction != null) {
            menu.add(Icon.EXPORT, string(activity, boundary.singleScript() ? R.string.log_export_single : R.string.log_export_all),
                    false, () -> exportAction.accept(all));
        }
        if (boundary.scope() == Scope.MODULE) {
            menu.add(Icon.DETAILS, string(activity, R.string.export_diagnostic_report), false, reportAction);
        }
        menu.add(Icon.DELETE, string(activity, boundary.clearLabel()), true, this::confirmClear);
        menu.show();
    }

    private void confirmClear() {
        Filter all = boundary.all();
        int count = log.count(all);
        if (count == 0) return;
        String subject = switch (boundary.scope()) {
            case MODULE -> string(activity, R.string.module_log);
            case NETWORK -> string(activity, R.string.network_log);
            case SCRIPT -> boundary.singleScript()
                    ? ModuleStrings.forHost(activity).getString(R.string.log_script_name,
                            ModuleLog.scriptName(page.args.getString("script_name", boundary.scriptId())))
                    : string(activity, R.string.script_log);
        };
        String heading = string(activity, boundary.clearLabel());
        Dialog dialog = page.dialog(heading);
        Context ctx = dialog.getContext();
        LinearLayout box = NativeUi.dialogContainer(ctx);
        box.addView(NativeUi.dialogHeroIcon(ctx, Icon.DELETE,
                NativeUi.errorContainer(ctx), NativeUi.onErrorContainer(ctx)));
        box.addView(NativeUi.dialogTitle(ctx, heading, true), new LayoutParams(-1, -2));
        TextView msg = NativeUi.dialogBody(ctx, ModuleStrings.forHost(activity).getString(
                R.string.log_clear_scope_message, subject, count), true);
        LayoutParams msgLp = new LayoutParams(-1, -2);
        msgLp.topMargin = dp(12);
        box.addView(msg, msgLp);

        LinearLayout btns = NativeUi.dialogActions(ctx, false);
        LayoutParams btnsLp = new LayoutParams(-1, -2);
        btnsLp.topMargin = dp(22);

        Button cancel = material.tonalButton(ctx);
        cancel.setText(string(page.activity, R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());
        btns.addView(cancel, new LayoutParams(-2, -2));
        Button ok = material.dangerButton(ctx);
        ok.setText(heading);
        ok.setOnClickListener(v -> {
            dialog.dismiss(); log.clear(all); expanded = 0; refresh(true);
            NativeUi.snackbar(this, ModuleStrings.forHost(activity).getString(R.string.log_cleared_scope, subject), null, null);
        });
        btns.addView(ok, new LayoutParams(-2, -2));
        box.addView(btns, btnsLp);
        NativeUi.presentDialog(activity, dialog, box, NativeUi.DIALOG_WIDE);
    }

    private int levelColor(ModuleLog.Entry entry) {
        Context ctx = getContext();
        if (entry.level() == ModuleLog.Level.ERROR) return NativeUi.error(ctx);
        if (entry.level() == ModuleLog.Level.WARN) return NativeUi.warning(ctx);
        if (entry.kind() == ModuleLog.Kind.OUTPUT) return NativeUi.accent(ctx);
        if (entry.requestStatus() == ModuleLog.RequestStatus.BLOCKED) {
            return NativeUi.success(ctx);
        }
        return NativeUi.color(ctx, android.R.attr.textColorSecondary);
    }

    private boolean showAccentStripe(ModuleLog.Entry entry) {
        return entry.level() == ModuleLog.Level.ERROR
                || entry.level() == ModuleLog.Level.WARN
                || entry.kind() == ModuleLog.Kind.OUTPUT
                || entry.requestStatus() == ModuleLog.RequestStatus.BLOCKED;
    }

    private String display(String text) {
        return DiagnosticMessages.display(ModuleStrings.forHost(getContext()), text);
    }

    private String title(ModuleLog.Entry entry) {
        return entry.scope() == Scope.MODULE || entry.source() == ModuleLog.Source.ADBLOCK
                || entry.source() == ModuleLog.Source.NATIVE
                || entry.source() == ModuleLog.Source.MODULE
                ? display(entry.title()) : entry.title();
    }

    private final class Row extends LinearLayout {
        final TextView dayHeader;
        final FrameLayout card;
        final View stripe;
        final TextView host = label(15, true), badge = label(11, true), meta = label(12, false), detail = label(12, true);
        final LinearLayout actionsRow;
        final Button copyUrlBtn, copyRuleBtn, copyOutputBtn, allowBtn;
        ModuleLog.Entry bound;

        Row() {
            super(ModuleLogPage.this.getContext());
            Context ctx = getContext();
            setOrientation(VERTICAL);
            setLayoutParams(new AbsListView.LayoutParams(-1, -2));

            dayHeader = label(13, false);
            dayHeader.setTextColor(NativeUi.accent(ctx));
            dayHeader.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            dayHeader.setPaddingRelative(dp(8), dp(12), dp(8), dp(6));
            dayHeader.setAccessibilityHeading(true);
            addView(dayHeader, new LayoutParams(-1, -2));

            card = new FrameLayout(ctx);
            card.setClipToOutline(true);
            NativeUi.selectable(card, 0);
            card.setFocusable(false);
            card.setDuplicateParentStateEnabled(true);
            addView(card, new LayoutParams(-1, -2));

            LinearLayout container = new LinearLayout(ctx);
            container.setOrientation(HORIZONTAL);
            card.addView(container, new FrameLayout.LayoutParams(-1, -2));

            stripe = new View(ctx);
            container.addView(stripe, new LayoutParams(dp(3), -1));

            LinearLayout body = new LinearLayout(ctx);
            body.setOrientation(VERTICAL);
            body.setPaddingRelative(dp(14), dp(11), dp(14), dp(11));
            container.addView(body, new LayoutParams(0, -2, 1));

            LinearLayout heading = new LinearLayout(ctx);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            body.addView(heading);
            host.setSingleLine(true);
            host.setEllipsize(TextUtils.TruncateAt.END);
            host.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            heading.addView(host, new LayoutParams(0, -2, 1));

            badge.setMaxWidth(dp(108));
            badge.setMaxLines(2);
            badge.setEllipsize(TextUtils.TruncateAt.END);
            badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            LayoutParams bp = new LayoutParams(-2, -2);
            bp.setMarginStart(dp(8));
            heading.addView(badge, bp);

            meta.setPadding(0, dp(3), 0, 0);
            meta.setSingleLine(true);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            body.addView(meta);

            detail.setTypeface(Typeface.MONOSPACE);
            detail.setBackground(NativeUi.shape(ctx, NativeUi.surface(ctx), 10));
            detail.setPadding(dp(12), dp(10), dp(12), dp(10));
            LayoutParams detailLp = new LayoutParams(-1, -2);
            detailLp.topMargin = dp(8);
            body.addView(detail, detailLp);

            actionsRow = ListUi.filters(body, 6, 0);
            ListUi.smallAction(material, actionsRow, string(page.activity, R.string.copy_details), () -> {
                if (bound != null) copyText(string(activity, R.string.log_details), detailsForCopy(bound));
            });
            copyOutputBtn = ListUi.smallAction(material, actionsRow, string(activity, R.string.log_copy_output), () -> {
                if (bound != null) copyText(string(activity, R.string.script_output), bound.scriptText());
            });
            copyRuleBtn = ListUi.smallAction(material, actionsRow, string(activity, R.string.copy_rule), () -> {
                if (bound != null) copyText(string(activity, R.string.rule), bound.rule());
            });
            copyUrlBtn = ListUi.smallAction(material, actionsRow, string(page.activity, R.string.copy_url), () -> {
                if (bound != null && !bound.targetUrl().isEmpty()) copyText(string(page.activity, R.string.url), bound.targetUrl());
            });
            allowBtn = ListUi.smallAction(material, actionsRow, string(page.activity, R.string.allow_domain), () -> {
                if (bound == null || allowRuleAction == null) return;
                String h = RemoteUrls.site(bound.targetUrl());
                if (!h.isEmpty()) allowRuleAction.accept("@@||" + h + "^");
            });
            for (int i = 0; i < actionsRow.getChildCount(); i++) {
                actionsRow.getChildAt(i).setMinimumHeight(dp(48));
            }
        }

        void bind(int position, ModuleLog.Entry entry) {
            boolean reused = bound == null || bound.id() != entry.id();
            bound = entry;
            Context ctx = getContext();
            String day = position < dayKeys.length ? dayKeys[position] : "";
            boolean firstInDay = position == 0 || !day.equals(dayKeys[position - 1]);
            boolean lastInDay = position == rows.size() - 1 || !day.equals(dayKeys[position + 1]);

            dayHeader.setVisibility(firstInDay && !day.isEmpty() ? VISIBLE : GONE);
            if (firstInDay) {
                dayHeader.setText(day);
                dayHeader.setPaddingRelative(dp(8), dp(position == 0 ? 6 : 14), dp(8), dp(6));
            }

            float topR = dp(firstInDay ? 20 : 5);
            float botR = dp(lastInDay ? 20 : 5);
            float[] radii = new float[]{topR, topR, topR, topR, botR, botR, botR, botR};
            GradientDrawable bg = card.getBackground() instanceof GradientDrawable existing ? existing : new GradientDrawable();
            bg.setColor(NativeUi.groupSurface(ctx));
            bg.setCornerRadii(radii);
            if (card.getBackground() != bg) card.setBackground(bg);
            NativeUi.selectable(card, radii);
            card.setFocusable(false);
            LayoutParams cardLp = (LayoutParams) card.getLayoutParams();
            cardLp.topMargin = firstInDay ? 0 : dp(2);
            card.setLayoutParams(cardLp);

            int color = levelColor(entry);
            boolean showStripe = showAccentStripe(entry);
            stripe.setVisibility(showStripe ? VISIBLE : GONE);
            if (showStripe) stripe.setBackgroundColor(color);

            host.setText(title(entry));

            String state = entry.status().isEmpty() ? levelLabel(entry.level()) : display(entry.status());
            if (entry.count() > 1) state += " ×" + entry.count();
            badge.setText(state);
            badge.setTextColor(color);
            badge.setVisibility(state.isEmpty() ? GONE : VISIBLE);

            String clock = entry.time() > 0 ? timeOnly.format(new Date(entry.time())) : "";
            StringBuilder metaText = new StringBuilder();
            if (!clock.isEmpty()) metaText.append(clock).append(" · ");
            if (boundary.scope() == Scope.MODULE && !entry.status().isEmpty()) {
                metaText.append(levelLabel(entry.level())).append(" · ");
            }
            metaText.append(sourceLabel(entry.source()));
            boolean moduleContext = boundary.scope() == Scope.MODULE && !entry.context().isEmpty();
            if (!moduleContext && !entry.context().isEmpty()) metaText.append(" · ").append(entry.context());
            meta.setText(metaText.toString());

            boolean open = expanded == entry.id();
            boolean showDetail = open && (moduleContext || !entry.details().isEmpty());
            detail.setVisibility(showDetail ? VISIBLE : GONE);
            String body = showDetail ? entry.displayDetails(ModuleStrings.forHost(getContext())) : "";
            if (open && moduleContext) body = (body.isEmpty() ? "" : body + "\n") + entry.context();
            detail.setText(body);
            detail.setTextIsSelectable(showDetail);
            HorizontalScrollView actionScroll = (HorizontalScrollView) actionsRow.getParent();
            actionScroll.setVisibility(open ? VISIBLE : GONE);
            if (open) {
                if (reused) actionScroll.scrollTo(0, 0);
                copyOutputBtn.setVisibility(entry.kind() == ModuleLog.Kind.OUTPUT ? VISIBLE : GONE);
                copyRuleBtn.setVisibility(entry.rule().isEmpty() ? GONE : VISIBLE);
                boolean hasUrl = boundary.scope() == Scope.NETWORK && !entry.targetUrl().isEmpty();
                copyUrlBtn.setVisibility(hasUrl ? VISIBLE : GONE);
                String h = hasUrl ? RemoteUrls.site(entry.targetUrl()) : "";
                allowBtn.setVisibility(allowRuleAction != null && entry.source() == ModuleLog.Source.ADBLOCK && !h.isEmpty()
                        ? VISIBLE : GONE);
            }
        }
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public ModuleLog.Entry getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return getItem(position).id(); }
        @Override public boolean hasStableIds() { return true; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Row row = recycled instanceof Row existing ? existing : new Row();
            row.bind(position, getItem(position));
            return row;
        }
    }
}
