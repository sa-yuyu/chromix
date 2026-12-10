// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.core.DiagnosticMessages;
import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;




import io.github.chromix.script.UserScript;
import io.github.chromix.adblock.AdBlockPageLog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Current-page records use their own history and do not expose module-log controls. */
public final class AdBlockPageLogPage extends LinearLayout {
    final View root;
    private final NativeUi material;
    private final AdBlockPageLog log;
    private final String pageAddress;
    private final Consumer<String> allowRule;
    private final EditText search;
    private final TextView summary;
    private final ListView list;
    private final Rows adapter = new Rows();
    private List<AdBlockPageLog.Entry> allRows = List.of();
    private List<AdBlockPageLog.Entry> rows = List.of();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.atomic.AtomicBoolean queued = new java.util.concurrent.atomic.AtomicBoolean();
    private final Runnable redraw = () -> { queued.set(false); refresh(); };
    private final Runnable changed = () -> { if (queued.compareAndSet(false, true)) main.postDelayed(redraw, 150); };
    private final DateFormat time = DateFormat.getTimeInstance(DateFormat.MEDIUM);
    private long expanded;

    AdBlockPageLogPage(ChromeSettingsPages.Page page, NativeUi material, AdBlockPageLog log) {
        this(page, material, log, null);
    }

    AdBlockPageLogPage(ChromeSettingsPages.Page page, NativeUi material, AdBlockPageLog log, Consumer<String> allowRule) {
        super(NativeUi.settingsContext(page.activity));
        this.material = material; this.log = log; this.allowRule = allowRule;
        pageAddress = page.args.getString("url", "");
        Context context = getContext();
        setOrientation(VERTICAL); setBackgroundColor(NativeUi.surface(context));
        NativeUi.focusPageOnAttach(this);

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(VERTICAL);
        addView(header, new LayoutParams(-1, -2));

        search = material.inputNoAutofill(context);
        search.setHint(string(getContext(), R.string.search_urls_types_or_matching_rules));
        search.setSingleLine(true);
        search.setTextSize(15);
        search.setMinHeight(dp(48));
        search.setPadding(dp(18), dp(10), dp(16), dp(10));
        search.setBackgroundTintList(null);
        search.setBackground(NativeUi.shape(context, NativeUi.groupSurface(context), 24));
        LayoutParams searchParams = new LayoutParams(-1, -2);
        searchParams.topMargin = dp(8);
        header.addView(search, searchParams);
        search.setText(page.args.getString("query", ""));

        summary = label(14, false);
        summary.setPadding(0, dp(10), 0, dp(8));
        header.addView(summary, new LayoutParams(-1, -2));

        TextView empty = label(14, false); empty.setText(string(getContext(), R.string.no_blocked_requests_on_this_page));
        empty.setGravity(Gravity.CENTER);
        addView(empty, new LayoutParams(-1, 0, 1));
        list = new ListView(context); list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        list.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        addView(list, new LayoutParams(-1, 0, 1));
        list.setEmptyView(empty); list.setAdapter(adapter);
        // Apply Chrome's horizontal inset once, inside the full-width list.
        root = NativeScriptUi.settingsFrame(context, this, (left, right) -> {
            header.setPadding(left, 0, right, 0);
            list.setPadding(left, 0, right, 0);
        });
        expanded = page.args.getLong("expanded");
        list.setOnItemClickListener((parent, view, position, id) -> {
            expanded = expanded == id ? 0 : id; adapter.notifyDataSetChanged();
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { applyFilter(); }
            @Override public void afterTextChanged(Editable s) {}
        });
        page.refresh = this::refresh;
        page.saveState = () -> {
            page.args.putLong("expanded", expanded);
            page.args.putString("query", search.getText().toString());
        };
        refresh();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow(); if (log != null) log.observe(changed); refresh();
    }
    @Override protected void onDetachedFromWindow() {
        if (log != null) log.removeObserver(changed);
        main.removeCallbacks(redraw); queued.set(false); super.onDetachedFromWindow();
    }

    private void refresh() {
        int first = list.getFirstVisiblePosition();
        int offset = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
        long anchor = first < rows.size() && (first > 0 || offset < 0) ? rows.get(first).id() : 0;
        AdBlockPageLog.Snapshot snapshot = log == null ? new AdBlockPageLog.Snapshot("", 0, List.of()) : log.snapshot(pageAddress);
        allRows = snapshot.entries();
        applyFilterInternal(snapshot.total(), anchor, offset);
    }

    private void applyFilter() {
        applyFilterInternal(allRows.size(), 0, 0);
    }

    private void applyFilterInternal(long total, long anchor, int offset) {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            rows = allRows;
        } else {
            List<AdBlockPageLog.Entry> filtered = new ArrayList<>();
            for (AdBlockPageLog.Entry e : allRows) {
                if (e.address().toLowerCase(Locale.ROOT).contains(q)
                        || e.details().toLowerCase(Locale.ROOT).contains(q)
                        || string(getContext(), typeLabel(e.type())).toLowerCase(Locale.ROOT).contains(q)
                        || e.type().toLowerCase(Locale.ROOT).contains(q)) {
                    filtered.add(e);
                }
            }
            rows = filtered;
        }
        String label = string(getContext(), R.string.blocked_on_this_page) + Math.max(total, allRows.size()) + string(getContext(), R.string.times);
        if (!q.isEmpty()) label += string(getContext(), R.string.matches) + rows.size() + string(getContext(), R.string.entries_label);
        else if (total > allRows.size()) label += string(getContext(), R.string.most_recent) + allRows.size() + string(getContext(), R.string.entries_label);
        summary.setText(label);
        adapter.notifyDataSetChanged();
        int position = 0;
        if (anchor != 0) for (int i = 0; i < rows.size(); i++) if (rows.get(i).id() == anchor) { position = i; break; }
        list.setSelectionFromTop(position, position == 0 ? 0 : offset);
    }

    public static int typeLabel(String type) {
        return switch (type == null ? "" : type) {
            case "main_frame" -> R.string.resource_main_document;
            case "popup" -> R.string.resource_popup;
            case "popunder" -> R.string.resource_pop_under;
            case "websocket" -> R.string.websocket;
            case "object" -> R.string.resource_plugin_object;
            case "script" -> R.string.resource_script;
            case "image" -> R.string.resource_image;
            case "stylesheet" -> R.string.resource_stylesheet;
            case "xmlhttprequest" -> R.string.resource_api_request;
            case "sub_frame" -> R.string.resource_subdocument;
            case "font" -> R.string.resource_font;
            case "media" -> R.string.resource_media;
            case "ping" -> R.string.resource_beacon;
            default -> R.string.network_request;
        };
    }

    private static String extractRule(AdBlockPageLog.Entry entry) {
        if (entry == null) return "";
        if (entry.rule() != null && !entry.rule().isEmpty()) return entry.rule();
        String details = entry.details();
        if (details == null || details.isEmpty()) return "";
        for (String line : details.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("命中规则　") || trimmed.startsWith("命中规则：")) return trimmed.substring(5).trim();
            if (trimmed.startsWith("规则　") || trimmed.startsWith("规则：")) return trimmed.substring(3).trim();
        }
        return details.trim();
    }

    private void copyText(String label, String text) {
        ClipboardManager cb = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (cb == null) return;
        cb.setPrimaryClip(ClipData.newPlainText(label, text));
        NativeUi.snackbar(this, string(getContext(), R.string.copied) + label, null, null);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView label(int size, boolean primary) {
        TextView view = new TextView(getContext()); view.setTextSize(size);
        view.setTextColor(NativeUi.color(getContext(), primary ? android.R.attr.textColorPrimary : android.R.attr.textColorSecondary));
        return view;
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

    private final class Row extends LinearLayout {
        final LinearLayout card;
        final TextView address = label(15, true), meta = label(12, false), details = label(14, true);
        final LinearLayout actionsRow;
        final Button copyUrlBtn, copyRuleBtn, allowHostBtn;
        AdBlockPageLog.Entry bound;

        Row() {
            super(AdBlockPageLogPage.this.getContext());
            setLayoutParams(new AbsListView.LayoutParams(-1, -2));
            setOrientation(VERTICAL);
            card = new LinearLayout(getContext());
            card.setOrientation(VERTICAL);
            card.setPadding(dp(16), dp(12), dp(16), dp(12));
            card.setClipToOutline(true);
            // ListView owns activation; inherit its row's press state and local touch hotspot.
            card.setFocusable(false);
            card.setDuplicateParentStateEnabled(true);
            addView(card, new LayoutParams(-1, -2));
            address.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            address.setEllipsize(TextUtils.TruncateAt.END); card.addView(address);
            meta.setPadding(0, dp(4), 0, dp(8)); card.addView(meta);
            details.setEllipsize(TextUtils.TruncateAt.END); card.addView(details);

            actionsRow = new LinearLayout(getContext());
            actionsRow.setOrientation(HORIZONTAL);
            actionsRow.setGravity(Gravity.CENTER_VERTICAL);
            actionsRow.setPadding(0, dp(10), 0, 0);
            copyUrlBtn = smallAction(actionsRow, string(getContext(), R.string.copy_url), () -> {
                if (bound != null) copyText(string(getContext(), R.string.url), bound.address());
            });
            copyRuleBtn = smallAction(actionsRow, string(getContext(), R.string.copy_rule), () -> {
                if (bound != null) copyText(string(getContext(), R.string.rule), extractRule(bound));
            });
            allowHostBtn = smallAction(actionsRow, string(getContext(), R.string.allow_domain), () -> {
                if (bound == null || allowRule == null) return;
                String host = UserScript.site(bound.address());
                if (host.isEmpty()) return;
                allowRule.accept("@@||" + host + "^");
            });
            card.addView(actionsRow, new LayoutParams(-1, -2));
        }
        void bind(AdBlockPageLog.Entry entry, int position, int total) {
            bound = entry;
            setPaddingRelative(0, position == 0 ? dp(2) : 0, 0, position == total - 1 ? dp(16) : dp(2));
            card.setBackground(NativeUi.groupedItemShape(getContext(), NativeUi.groupSurface(getContext()), position, total));
            NativeUi.selectable(card, position == 0 || position == total - 1 ? 20 : 5);
            card.setFocusable(false);
            boolean open = expanded == entry.id();
            address.setMaxLines(open ? Integer.MAX_VALUE : 2); address.setText(entry.address());
            meta.setText(string(getContext(), typeLabel(entry.type())) + " · " + time.format(new Date(entry.time())));
            details.setMaxLines(open ? Integer.MAX_VALUE : 6); details.setText(DiagnosticMessages.display(ModuleStrings.forHost(getContext()), entry.details()));
            actionsRow.setVisibility(open ? VISIBLE : GONE);
            if (open) {
                copyRuleBtn.setVisibility(entry.details().trim().isEmpty() ? GONE : VISIBLE);
                String host = UserScript.site(entry.address());
                allowHostBtn.setVisibility(allowRule != null && !host.isEmpty() ? VISIBLE : GONE);
            }
        }
    }
    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public AdBlockPageLog.Entry getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return getItem(position).id(); }
        @Override public boolean hasStableIds() { return true; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Row row = recycled instanceof Row existing ? existing : new Row();
            row.bind(getItem(position), position, rows.size());
            return row;
        }
    }
}
