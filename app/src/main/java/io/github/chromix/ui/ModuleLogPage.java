// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.core.DiagnosticMessages;
import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;




import io.github.chromix.script.UserScript;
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
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Structured module log UI with compact M3 header, day-grouped Expressive list, and selectable detail blocks. */
final class ModuleLogPage extends LinearLayout {
    private static final int PAGE_SIZE = 100;
    private static final int CHIP_ALL = 0;
    private static final int CHIP_ERROR = 1;
    private static final int CHIP_WARN = 2;
    private static final int CHIP_OUTPUT = 3;
    private static final int CHIP_REQUEST = 4;

    final View root;
    private final ChromeSettingsPages.Page page;
    private final Activity activity;
    private final NativeUi material;
    private final ModuleLog log;
    private final Runnable exportAction;
    private final Consumer<String> allowRuleAction;
    private final EditText search;
    private final Button[] chips = new Button[5];
    private final Button sourceChip;
    private final CompoundButton record;
    private final Button exportBtn, clear, loadMoreBtn;
    private final TextView storage, empty;
    private final ListView list;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat timeOnly = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
    private final SimpleDateFormat fullDay = new SimpleDateFormat("yyyy/M/d", Locale.getDefault());
    private final Rows adapter = new Rows();
    private List<ModuleLog.Entry> rows = Collections.emptyList();
    private String[] dayKeys = new String[0];
    private ModuleLog.Source sourceFilter;
    private int chipFilter = CHIP_ALL;
    private int pageLimit = PAGE_SIZE;
    private boolean hasMore;
    private String lastQuery = "";
    private long revision = -1, expanded;
    private boolean syncing, queued;
    private final Runnable redraw = () -> { queued = false; refresh(false); };
    private final Runnable changed = () -> {
        if (queued) return;
        queued = true;
        main.post(redraw);
    };

    ModuleLogPage(ChromeSettingsPages.Page page, NativeUi material, ModuleLog log,
                  Runnable exportAction, Consumer<String> allowRuleAction) {
        super(NativeUi.settingsContext(page.activity));
        this.page = page;
        this.activity = page.activity;
        this.material = material;
        this.log = log;
        this.exportAction = exportAction;
        this.allowRuleAction = allowRuleAction;
        Context context = getContext();
        setOrientation(VERTICAL);
        setBackgroundColor(NativeUi.surface(context));
        NativeUi.focusPageOnAttach(this);

        LinearLayout top = new LinearLayout(context);
        top.setOrientation(VERTICAL);
        addView(top, new LayoutParams(-1, -2));

        // 1. Search bar
        search = material.inputNoAutofill(context);
        search.setHint(string(page.activity, R.string.search_titles_urls_rules_scripts_or_details));
        search.setSingleLine(true);
        search.setTextSize(15);
        search.setMinHeight(dp(48));
        search.setPadding(dp(18), dp(10), dp(16), dp(10));
        search.setBackgroundTintList(null);
        search.setBackground(NativeUi.shape(context, NativeUi.groupSurface(context), 24));
        LayoutParams searchParams = new LayoutParams(-1, -2);
        searchParams.topMargin = dp(8);
        top.addView(search, searchParams);
        search.setText(page.args.getString("query", ""));
        lastQuery = search.getText().toString();

        // 2. Scrollable M3 Filter Chips (levels/kinds + source dropdown chip)
        HorizontalScrollView chipScroll = new HorizontalScrollView(context);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LayoutParams chipScrollParams = new LayoutParams(-1, -2);
        chipScrollParams.topMargin = dp(4);
        top.addView(chipScroll, chipScrollParams);
        LinearLayout chipRow = new LinearLayout(context);
        chipRow.setOrientation(HORIZONTAL);
        chipScroll.addView(chipRow, new ViewGroup.LayoutParams(-2, -2));

        chipFilter = Math.max(0, Math.min(CHIP_REQUEST, page.args.getInt("chip", CHIP_ALL)));
        String[] chipNames = {string(page.activity, R.string.all), string(page.activity, R.string.errors_label_text), string(page.activity, R.string.warnings), string(page.activity, R.string.script_output), string(page.activity, R.string.network_request)};
        for (int i = 0; i < chipNames.length; i++) {
            final int idx = i;
            Button chip = material.button(context, false);
            chip.setText(chipNames[i]);
            chip.setOnClickListener(v -> {
                if (chipFilter == idx) return;
                chipFilter = idx;
                pageLimit = PAGE_SIZE;
                expanded = 0;
                refresh(true);
                scrollToTop();
            });
            LayoutParams cp = new LayoutParams(-2, -2);
            if (i > 0) cp.setMarginStart(dp(6));
            chipRow.addView(chip, cp);
            chips[i] = chip;
        }

        int selection = page.args.getInt("source");
        ModuleLog.Source[] allSources = ModuleLog.Source.values();
        if (selection < 0 || selection > allSources.length) selection = 0;
        sourceFilter = selection == 0 ? null : allSources[selection - 1];

        sourceChip = material.button(context, false);
        sourceChip.setContentDescription(string(page.activity, R.string.filter_log_by_source));
        sourceChip.setOnClickListener(v -> showSourcePicker());
        LayoutParams srcLp = new LayoutParams(-2, -2);
        srcLp.setMarginStart(dp(6));
        chipRow.addView(sourceChip, srcLp);

        // 3. Single compact utility strip: Recording toggle on left, Export + Clear on right
        LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(2), 0, 0, dp(2));
        top.addView(bar, new LayoutParams(-1, -2));

        LinearLayout recWrap = new LinearLayout(context);
        recWrap.setOrientation(HORIZONTAL);
        recWrap.setGravity(Gravity.CENTER_VERTICAL);
        recWrap.setMinimumHeight(dp(48));
        TextView recLabel = label(14, true);
        recLabel.setText(string(page.activity, R.string.record_network_requests));
        recLabel.setSingleLine(true);
        recLabel.setEllipsize(TextUtils.TruncateAt.END);
        recWrap.addView(recLabel, new LayoutParams(-2, -2));

        record = material.toggle(context);
        record.setText("");
        record.setContentDescription(string(page.activity, R.string.record_network_requests));
        record.setMinHeight(dp(48));
        record.setChecked(log.recording());
        LayoutParams recSwitchLp = new LayoutParams(-2, -2);
        recSwitchLp.setMarginStart(dp(10));
        recWrap.addView(record, recSwitchLp);
        recWrap.setOnClickListener(v -> record.toggle());
        bar.addView(recWrap, new LayoutParams(-2, -2));

        bar.addView(new View(context), new LayoutParams(0, 1, 1));

        exportBtn = material.compactOutlinedButton(context);
        exportBtn.setText(string(page.activity, R.string.export));
        exportBtn.setContentDescription(string(page.activity, R.string.export_diagnostic_log));
        exportBtn.setTooltipText(string(page.activity, R.string.export_diagnostic_log));
        exportBtn.setVisibility(exportAction != null ? VISIBLE : GONE);
        exportBtn.setOnClickListener(v -> { if (exportAction != null) exportAction.run(); });
        LayoutParams exportLp = new LayoutParams(-2, -2);
        exportLp.setMarginEnd(dp(4));
        bar.addView(exportBtn, exportLp);

        clear = material.iconButton(context);
        clear.setText("");
        clear.setContentDescription(string(page.activity, R.string.clear_log));
        clear.setTooltipText(string(page.activity, R.string.clear_log));
        NativeUi.centeredIcon(clear, "删除");
        bar.addView(clear, new LayoutParams(dp(48), dp(48)));

        storage = label(13, false);
        storage.setTextColor(NativeUi.warning(context));
        storage.setPadding(dp(2), dp(2), dp(2), dp(4));
        top.addView(storage, new LayoutParams(-1, -2));

        empty = label(14, false);
        empty.setGravity(Gravity.CENTER);
        addView(empty, new LayoutParams(-1, 0, 1));

        list = new ListView(context);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        list.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);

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
            if (!syncing) log.recording(checked);
        });
        clear.setOnClickListener(v -> confirmClear());
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= rows.size()) return;
            expanded = expanded == id ? 0 : id;
            adapter.notifyDataSetChanged();
        });

        page.refresh = () -> refresh(true);
        page.saveState = () -> {
            page.args.putInt("source", sourceFilter == null ? 0 : sourceFilter.ordinal() + 1);
            page.args.putInt("chip", chipFilter);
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
        queued = false;
        super.onDetachedFromWindow();
    }

    private void showSourcePicker() {
        Dialog dialog = page.dialog(string(page.activity, R.string.filter_by_source));
        Context ctx = dialog.getContext();
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(VERTICAL);
        box.setPadding(0, dp(22), 0, dp(16));
        box.setBackground(NativeUi.dialogBackground(ctx));
        box.setElevation(dp(6));

        TextView title = NativeUi.dialogTitle(ctx, string(page.activity, R.string.filter_by_source), false);
        title.setPaddingRelative(dp(24), 0, dp(24), dp(12));
        box.addView(title, new LayoutParams(-1, -2));

        ModuleLog.Source[] all = ModuleLog.Source.values();
        for (int i = 0; i <= all.length; i++) {
            final ModuleLog.Source choice = i == 0 ? null : all[i - 1];
            boolean selected = choice == sourceFilter;
            TextView opt = label(15, true);
            opt.setText((selected ? "✓  " : "     ") + (choice == null ? string(page.activity, R.string.all_sources) : sourceLabel(choice)));
            if (selected) {
                opt.setTextColor(NativeUi.accent(ctx));
                opt.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            }
            opt.setGravity(Gravity.CENTER_VERTICAL);
            opt.setMinHeight(dp(52));
            opt.setPaddingRelative(dp(24), dp(10), dp(24), dp(10));
            NativeUi.selectable(opt, 0);
            opt.setOnClickListener(v -> {
                dialog.dismiss();
                if (sourceFilter != choice) {
                    sourceFilter = choice;
                    pageLimit = PAGE_SIZE;
                    expanded = 0;
                    refresh(true);
                    scrollToTop();
                }
            });
            box.addView(opt, new LayoutParams(-1, -2));
        }

        LinearLayout footer = new LinearLayout(ctx);
        footer.setGravity(Gravity.END);
        footer.setPaddingRelative(dp(20), dp(12), dp(20), 0);
        Button cancel = material.tonalButton(ctx);
        cancel.setText(string(page.activity, R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());
        footer.addView(cancel, new LayoutParams(-2, -2));
        box.addView(footer, new LayoutParams(-1, -2));

        NativeUi.presentDialog(activity, dialog, box, 360);
    }

    private void refresh(boolean force) {
        syncing = true;
        try { record.setChecked(log.recording()); }
        finally { syncing = false; }

        String problem = log.storageProblem();
        storage.setText(problem);
        storage.setVisibility(problem.isEmpty() ? GONE : VISIBLE);

        ModuleLog.Counts counts = log.counts(sourceFilter);
        updateChips(counts);

        String q = search.getText().toString();
        long next = log.revision();
        if (force || revision != next || !q.equals(lastQuery)) {
            int first = list.getFirstVisiblePosition();
            int offset = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
            long anchor = first >= 0 && first < rows.size() && (first > 0 || offset < 0) ? rows.get(first).id() : 0;

            ModuleLog.Level levelFilter = chipFilter == CHIP_ERROR ? ModuleLog.Level.ERROR
                    : chipFilter == CHIP_WARN ? ModuleLog.Level.WARN : null;
            ModuleLog.Kind kindFilter = chipFilter == CHIP_OUTPUT ? ModuleLog.Kind.OUTPUT
                    : chipFilter == CHIP_REQUEST ? ModuleLog.Kind.REQUEST : null;

            List<ModuleLog.Entry> fetched = log.query(sourceFilter, levelFilter, kindFilter, q, 0, pageLimit + 1);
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
        clear.setEnabled(!log.isEmpty());
        exportBtn.setEnabled(!log.isEmpty());
        if (rows.isEmpty()) {
            empty.setText(!q.trim().isEmpty() ? string(page.activity, R.string.no_matching_entries)
                    : sourceFilter == null ? string(page.activity, R.string.no_log_entries) : string(page.activity, R.string.none) + sourceLabel(sourceFilter) + string(page.activity, R.string.log));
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
            case SCRIPT -> R.string.userscripts;
            case ADBLOCK -> R.string.adblock;
        });
    }

    private String levelLabel(ModuleLog.Level level) {
        return string(page.activity, switch (level) {
            case INFO -> R.string.log_info;
            case DEBUG -> R.string.log_debug;
            case WARN -> R.string.warnings;
            case ERROR -> R.string.errors;
        });
    }

    private void updateChips(ModuleLog.Counts counts) {
        String[] labels = {
                string(page.activity, R.string.all_label) + counts.total(),
                string(page.activity, R.string.errors_label_text) + (counts.errors() > 0 ? " " + counts.errors() : ""),
                string(page.activity, R.string.warnings) + (counts.warnings() > 0 ? " " + counts.warnings() : ""),
                string(page.activity, R.string.script_output) + (counts.outputs() > 0 ? " " + counts.outputs() : ""),
                string(page.activity, R.string.network_request) + (counts.requests() > 0 ? " " + counts.requests() : "")
        };
        for (int i = 0; i < chips.length; i++) {
            NativeUi.styleFilterChip(chips[i], i == chipFilter, labels[i]);
        }
        boolean filteredSource = sourceFilter != null;
        String srcLabel = filteredSource ? string(page.activity, R.string.source) + sourceLabel(sourceFilter) + " ▾" : string(page.activity, R.string.source_label);
        NativeUi.styleFilterChip(sourceChip, filteredSource, srcLabel);
        if (filteredSource) sourceChip.setText(srcLabel);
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
        TextView view = new TextView(getContext());
        view.setTextSize(size);
        view.setTextColor(NativeUi.color(getContext(), primary ? android.R.attr.textColorPrimary : android.R.attr.textColorSecondary));
        return view;
    }

    private void copyText(String label, String text) {
        NativeUi.copyText(getContext(), this, label, text, string(page.activity, R.string.copied) + label);
    }

    private void confirmClear() {
        if (log.isEmpty()) return;
        Dialog dialog = page.dialog(string(page.activity, R.string.clear_log));
        Context ctx = dialog.getContext();
        LinearLayout box = NativeUi.dialogContainer(ctx);
        box.addView(NativeUi.dialogHeroIcon(ctx, "删除",
                NativeUi.errorContainer(ctx), NativeUi.onErrorContainer(ctx)));
        box.addView(NativeUi.dialogTitle(ctx, string(page.activity, R.string.clear_log), true), new LayoutParams(-1, -2));
        TextView msg = NativeUi.dialogBody(ctx, string(page.activity, R.string.clear_network_requests_only_to_keep_errors_and), true);
        LayoutParams msgLp = new LayoutParams(-1, -2);
        msgLp.topMargin = dp(12);
        box.addView(msg, msgLp);

        LinearLayout btns = new LinearLayout(ctx);
        btns.setOrientation(HORIZONTAL);
        btns.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LayoutParams btnsLp = new LayoutParams(-1, -2);
        btnsLp.topMargin = dp(22);

        Button cancel = material.tonalButton(ctx);
        cancel.setText(string(page.activity, R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());
        LayoutParams cp = new LayoutParams(-2, -2);
        cp.setMarginEnd(dp(8));
        btns.addView(cancel, cp);
        if (log.hasRequests()) {
            Button clearReq = material.outlinedButton(ctx);
            clearReq.setText(string(page.activity, R.string.clear_requests));
            clearReq.setOnClickListener(v -> {
                dialog.dismiss(); log.clearRequests(); expanded = 0; refresh(true);
                NativeUi.snackbar(this, string(page.activity, R.string.network_requests_cleared), null, null);
            });
            LayoutParams rp = new LayoutParams(-2, -2);
            rp.setMarginEnd(dp(8));
            btns.addView(clearReq, rp);
        }
        Button ok = material.dangerButton(ctx);
        ok.setText(string(page.activity, R.string.clear_all));
        ok.setOnClickListener(v -> {
            dialog.dismiss(); log.clear(); expanded = 0; refresh(true);
            NativeUi.snackbar(this, string(page.activity, R.string.log_cleared), null, null);
        });
        btns.addView(ok, new LayoutParams(-2, -2));
        box.addView(btns, btnsLp);
        NativeUi.presentDialog(activity, dialog, box, 420);
    }

    private int levelColor(ModuleLog.Entry entry) {
        Context ctx = getContext();
        if (entry.level() == ModuleLog.Level.ERROR) return NativeUi.error(ctx);
        if (entry.level() == ModuleLog.Level.WARN) return NativeUi.warning(ctx);
        if (entry.kind() == ModuleLog.Kind.OUTPUT) return NativeUi.accent(ctx);
        if (entry.kind() == ModuleLog.Kind.REQUEST && "已拦截".equals(entry.status())) {
            return NativeUi.success(ctx);
        }
        return NativeUi.color(ctx, android.R.attr.textColorSecondary);
    }

    private boolean showAccentStripe(ModuleLog.Entry entry) {
        return entry.level() == ModuleLog.Level.ERROR
                || entry.level() == ModuleLog.Level.WARN
                || entry.kind() == ModuleLog.Kind.OUTPUT
                || (entry.kind() == ModuleLog.Kind.REQUEST && "已拦截".equals(entry.status()));
    }

    private Button smallAction(LinearLayout parent, String text, Runnable action) {
        Button b = material.compactOutlinedButton(getContext());
        b.setText(text);
        b.setTextSize(12);
        b.setFocusable(false);
        b.setOnClickListener(v -> action.run());
        LayoutParams p = new LayoutParams(-2, -2);
        p.setMarginEnd(dp(8));
        parent.addView(b, p);
        return b;
    }

    private String display(String text) {
        return DiagnosticMessages.display(ModuleStrings.forHost(getContext()), text);
    }

    private String title(ModuleLog.Entry entry) {
        return entry.source() == ModuleLog.Source.ADBLOCK || entry.source() == ModuleLog.Source.NATIVE
                ? display(entry.title()) : entry.title();
    }

    private final class Row extends LinearLayout {
        final TextView dayHeader;
        final FrameLayout card;
        final View stripe;
        final TextView host = label(15, true), badge = label(11, true), meta = label(12, false), detail = label(12, true);
        final LinearLayout actionsRow;
        final Button copyDetailBtn, copyUrlBtn, allowBtn;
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

            badge.setPadding(dp(8), dp(2), dp(8), dp(2));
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

            actionsRow = new LinearLayout(ctx);
            actionsRow.setOrientation(HORIZONTAL);
            actionsRow.setPadding(0, dp(6), 0, 0);
            copyDetailBtn = smallAction(actionsRow, string(page.activity, R.string.copy_details), () -> {
                if (bound == null) return;
                StringBuilder sb = new StringBuilder();
                sb.append('[').append(levelLabel(bound.level())).append("][").append(sourceLabel(bound.source())).append("] ")
                        .append(title(bound));
                if (!bound.status().isEmpty()) sb.append(" (").append(display(bound.status())).append(')');
                if (!bound.context().isEmpty()) sb.append('\n').append(bound.context());
                if (!bound.rule().isEmpty()) sb.append(string(page.activity, R.string.matching_rule)).append(bound.rule());
                if (!bound.details().isEmpty()) sb.append('\n').append(bound.displayDetails(ModuleStrings.forHost(getContext())));
                copyText(string(page.activity, R.string.log_details), sb.toString());
            });
            copyUrlBtn = smallAction(actionsRow, string(page.activity, R.string.copy_url), () -> {
                if (bound != null && !bound.targetUrl().isEmpty()) copyText(string(page.activity, R.string.url), bound.targetUrl());
            });
            allowBtn = smallAction(actionsRow, string(page.activity, R.string.allow_domain), () -> {
                if (bound == null || allowRuleAction == null) return;
                String h = UserScript.site(bound.targetUrl());
                if (!h.isEmpty()) allowRuleAction.accept("@@||" + h + "^");
            });
            body.addView(actionsRow, new LayoutParams(-1, -2));
        }

        void bind(int position, ModuleLog.Entry entry) {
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
            GradientDrawable bg = card.getBackground() instanceof GradientDrawable existing ? existing : new GradientDrawable();
            bg.setColor(NativeUi.groupSurface(ctx));
            bg.setCornerRadii(new float[]{topR, topR, topR, topR, botR, botR, botR, botR});
            if (card.getBackground() != bg) card.setBackground(bg);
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
            GradientDrawable pill = badge.getBackground() instanceof GradientDrawable existingPill ? existingPill : new GradientDrawable();
            pill.setCornerRadius(dp(10));
            pill.setColor((color & 0x00FFFFFF) | 0x22000000);
            if (badge.getBackground() != pill) badge.setBackground(pill);

            String clock = entry.time() > 0 ? timeOnly.format(new Date(entry.time())) : "";
            StringBuilder metaText = new StringBuilder();
            if (!clock.isEmpty()) metaText.append(clock).append(" · ");
            metaText.append(sourceLabel(entry.source()));
            if (!entry.context().isEmpty()) metaText.append(" · ").append(entry.context());
            meta.setText(metaText.toString());

            boolean open = expanded == entry.id();
            boolean showDetail = open && !entry.details().isEmpty();
            detail.setVisibility(showDetail ? VISIBLE : GONE);
            detail.setText(showDetail ? entry.displayDetails(ModuleStrings.forHost(getContext())) : "");
            detail.setTextIsSelectable(showDetail);
            actionsRow.setVisibility(open ? VISIBLE : GONE);
            if (open) {
                boolean hasUrl = !entry.targetUrl().isEmpty();
                copyUrlBtn.setVisibility(hasUrl ? VISIBLE : GONE);
                String h = hasUrl ? UserScript.site(entry.targetUrl()) : "";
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
