package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;

import io.github.chromix.R;




import io.github.chromix.BuildConfig;
import io.github.chromix.ScriptEditorActivity;
import io.github.chromix.script.ScriptDraft;
import io.github.chromix.script.ScriptEditorBridge;
import io.github.chromix.script.ScriptEditorBuffer;
import io.github.chromix.script.ScriptRemote;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.script.ScriptUpdateController;
import io.github.chromix.script.UserScript;
import io.github.chromix.core.DiagnosticMessages;
import io.github.chromix.core.ModuleLog;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** Userscript management list, URL/file import flows, and script editor bridge. */
final class ScriptManagerPage {
    static final int EDIT_SCRIPT = 28744;

    private record EditRequest(ScriptDraft draft, ScriptStore.Entry original, android.os.Binder bridge) {}

    private final NativeScriptUi ui;
    private final ScriptStore store;
    private final ScriptUpdateController updater;
    private final BackupTransferController transfers;
    private final ScriptRemote remote;
    private final ExecutorService network;
    private final ModuleLog log;
    private final Map<Activity, EditRequest> pendingEdits = new WeakHashMap<>();
    private final Map<Activity, Dialog> onlineInstalls = new WeakHashMap<>();

    ScriptManagerPage(NativeScriptUi ui, ScriptStore store, ScriptUpdateController updater,
            BackupTransferController transfers, ScriptRemote remote, ExecutorService network, ModuleLog log) {
        this.ui = ui;
        this.store = store;
        this.updater = updater;
        this.transfers = transfers;
        this.remote = remote;
        this.network = network;
        this.log = log;
    }

    void destroy(Activity activity) {
        onlineInstalls.remove(activity);
        pendingEdits.remove(activity);
    }

    private void scriptFailure(ScriptStore.Entry entry, String stage, Exception failure) {
        log.failure(ModuleLog.Source.SCRIPT, entry == null ? "" : entry.id, stage,
                entry == null ? "" : ModuleLog.scriptName(entry.script.name), failure);
    }

    private void menuButton(LinearLayout row, String glyph, int label, Consumer<View> show) {
        Button button = ui.material.iconButton(row.getContext());
        button.setContentDescription(string(row.getContext(), label));
        button.setTooltipText(button.getContentDescription());
        NativeUi.centeredIcon(button, glyph);
        button.setOnClickListener(v -> ui.attempt(v.getContext(), () -> show.accept(v)));
        int size = NativeUi.dp(row.getContext(), UiMetrics.CONTROL_HEIGHT);
        row.addView(button, new LinearLayout.LayoutParams(size, size));
    }

    private final class ManagerList {
        final LinearLayout layout, header;
        final ListView list;
        final TextView empty;
        final TextView search;
        final ScriptRefreshLayout pull;
        boolean wasBusy;
        final View root;

        ManagerList(ChromeSettingsPages.Page page) {
            Activity activity = page.activity;
            var strings = ModuleStrings.forHost(activity);
            layout = ui.pageLayout(activity); Context context = layout.getContext();
            layout.setFocusableInTouchMode(true);
            // Keep Chrome's inset on the content, so the scroll track can reach the page edge.
            layout.setPadding(0, NativeScriptUi.dp(context, 4), 0, 0);
            header = new LinearLayout(context); header.setOrientation(LinearLayout.VERTICAL);
            layout.addView(header, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout searchRow = ui.actions(header);
            search = ListUi.search(searchRow, ui.material.manualSearchInput(context),
                    strings.getString(R.string.search_scripts), page.args.getString("query", ""));
            ChromeUiIcon loupe = new ChromeUiIcon(context, "搜索");
            loupe.setTint(NativeUi.color(context, android.R.attr.textColorSecondary));
            search.setCompoundDrawablesRelativeWithIntrinsicBounds(loupe, null, null, null);
            search.setCompoundDrawablePadding(NativeUi.dp(context, 8));
            ui.iconAction(searchRow, "+", strings.getString(R.string.add_script), () -> addScriptOptions(activity));
            menuButton(searchRow, "更多", R.string.script_list_actions, anchor -> {
                AnchoredMenu menu = new AnchoredMenu(anchor);
                if (updater.isBatchRunning()) {
                    NativeUi.snackbar(anchor, DiagnosticMessages.display(strings, updater.statusText()), null, null);
                    return;
                }
                boolean checking = updater.isChecking();
                menu.add(checking ? "关闭" : "检查更新", strings.getString(checking
                        ? R.string.script_stop_check : R.string.script_update_check), false, () -> {
                    if (checking == updater.isChecking() && !updater.isBatchRunning()) updater.checkUpdates();
                });
                if (!checking && updater.availableCount() > 0) {
                    menu.add("下载", strings.getString(R.string.update_all), false, updater::installAllUpdates);
                }
                menu.show();
            });
            list = ListUi.list(context);
            list.setItemsCanFocus(true);
            pull = new ScriptRefreshLayout(list, NativeUi.accent(context));
            layout.addView(pull, new LinearLayout.LayoutParams(-1, 0, 1));
            pull.onRefresh = updater::checkUpdates;
            empty = ListUi.label(context, UiMetrics.BODY, false);
            empty.setGravity(Gravity.CENTER);
            pull.addView(empty, new android.widget.FrameLayout.LayoutParams(-1, -1));
            pull.setClickable(true);
            list.setEmptyView(empty);
            root = NativeScriptUi.settingsFrame(context, layout, (left, right) -> {
                header.setPadding(left, 0, right, 0);
                list.setPadding(left, 0, right, 0);
            });
            search.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    page.refresh.run();
                    list.setSelection(0);
                }
                public void afterTextChanged(Editable value) {}
            });
            page.saveState = () -> page.args.putString("query", search.getText().toString());
        }
    }

    View buildManager(ChromeSettingsPages.Page page) {
        updater.prepareForDisplay();
        Activity activity = page.activity;
        var strings = ModuleStrings.forHost(activity);
        ManagerList view = new ManagerList(page);

        final int[] filterMode = {Math.max(0, Math.min(2, page.args.getInt("script_filter", 0)))};
        ScriptRows rows = new ScriptRows(page, view);
        view.list.setAdapter(rows);
        LinearLayout filters = ui.actions(view.header);
        LinearLayout chipRow = ListUi.filters(filters, 2, 4);
        int[] sorts = {R.string.script_sort_default, R.string.script_sort_name, R.string.script_sort_recent};
        menuButton(filters, "排序", R.string.script_sort, anchor -> {
            AnchoredMenu menu = new AnchoredMenu(anchor);
            for (int i = 0; i < sorts.length; i++) {
                int order = i;
                menu.add(page.args.getInt("script_sort") == i ? "保存" : "排序", strings.getString(sorts[i]), false, () -> {
                    page.args.putInt("script_sort", order);
                    page.refresh.run();
                    view.list.setSelection(0);
                });
            }
            menu.show();
        });
        Button[] filterChips = new Button[3];
        for (int i = 0; i < filterChips.length; i++) {
            final int idx = i;
            Button chip = ListUi.chip(chipRow, ui.material);
            chip.setOnClickListener(v -> {
                if (filterMode[0] == idx) return;
                filterMode[0] = idx;
                page.refresh.run();
                view.list.setSelection(0);
            });
            filterChips[i] = chip;
        }
        Runnable prevSave = page.saveState;
        page.saveState = () -> {
            if (prevSave != null) prevSave.run();
            page.args.putInt("script_filter", filterMode[0]);
            page.args.putString("script_expanded", rows.expandedId);
        };

        page.refresh = () -> {
            boolean checkingNow = updater.isChecking();
            boolean batchRunning = updater.isBatchRunning();
            int availableCount = updater.availableCount();
            boolean busy = checkingNow || batchRunning;
            view.pull.canRefresh = !busy;
            view.pull.refreshing(checkingNow);
            if (view.wasBusy && !busy && view.root.isShown()) {
                String status = DiagnosticMessages.display(strings, updater.statusText());
                String hint = updater.hintText();
                if (!hint.isEmpty()) status += " · " + DiagnosticMessages.display(strings, hint);
                NativeUi.snackbar(view.root, status, null, null);
            }
            view.wasBusy = busy;

            List<ScriptStore.Entry> allEntries = store.all();
            int enabledCount = 0;
            for (ScriptStore.Entry e : allEntries) if (e.enabled) enabledCount++;
            String[] chipLabels = {
                    strings.getString(R.string.all_scripts_count, allEntries.size()),
                    strings.getString(R.string.enabled_scripts_count, enabledCount),
                    strings.getString(R.string.update_available) + (availableCount > 0 ? " " + availableCount : "")
            };
            for (int i = 0; i < filterChips.length; i++) {
                NativeUi.styleFilterChip(filterChips[i], i == filterMode[0], chipLabels[i]);
            }

            String query = view.search.getText().toString().toLowerCase(Locale.ROOT);
            List<ScriptStore.Entry> visible = new ArrayList<>();
            for (ScriptStore.Entry e : allEntries) {
                ScriptUpdateController.UpdateState st = updater.stateFor(e);
                boolean hasUpd = st != null && st.check != null && st.check.available();
                if (filterMode[0] == 1 && !e.enabled) continue;
                if (filterMode[0] == 2 && !hasUpd) continue;
                if (!query.isEmpty()) {
                    String author = String.join(" ", e.script.values("author")).toLowerCase(Locale.ROOT);
                    if (!e.script.name.toLowerCase(Locale.ROOT).contains(query) && !author.contains(query)) continue;
                }
                visible.add(e);
            }

            switch (page.args.getInt("script_sort")) {
                case 1 -> {
                    java.text.Collator collator = java.text.Collator.getInstance(strings.getConfiguration().getLocales().get(0));
                    visible.sort((a, b) -> collator.compare(a.script.name, b.script.name));
                }
                case 2 -> visible.sort((a, b) -> Long.compare(b.updatedAt, a.updatedAt));
            }
            if (visible.isEmpty()) ListUi.emptyIcon(view.empty, allEntries.isEmpty() ? "用户脚本" : "搜索");
            if (visible.isEmpty()) view.empty.setText(strings.getString(allEntries.isEmpty()
                    ? R.string.no_scripts : R.string.no_matches));
            rows.entries = visible;
            rows.notifyDataSetChanged();
        };
        ui.updateObservers.add(new WeakReference<>(page));
        page.refresh.run();
        return view.root;
    }

    private final class ScriptRows extends BaseAdapter {
        final ChromeSettingsPages.Page page;
        final ManagerList view;
        final Activity activity;
        final Context context;
        List<ScriptStore.Entry> entries = List.of();
        String expandedId, revealId;

        ScriptRows(ChromeSettingsPages.Page page, ManagerList view) {
            this.page = page;
            this.view = view;
            activity = page.activity;
            context = view.list.getContext();
            expandedId = page.args.getString("script_expanded", "");
        }

        @Override public int getCount() { return entries.size(); }
        @Override public ScriptStore.Entry getItem(int position) { return entries.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Row row = recycled == null ? new Row() : (Row) recycled;
            row.bind(getItem(position), position);
            return row;
        }

        private final class Row extends LinearLayout {
            final LinearLayout item, head;
            final ImageView icon;
            final android.graphics.drawable.Drawable placeholder;
            final TextView titleView, metaView;
            final CompoundButton toggle;

            Row() {
                super(ScriptRows.this.context);
                setOrientation(VERTICAL);
                item = new LinearLayout(context);
                item.setOrientation(VERTICAL);
                item.setClipToOutline(true);
                addView(item, new LayoutParams(-1, -2));
                head = new LinearLayout(context);
                head.setOrientation(HORIZONTAL);
                head.setGravity(Gravity.CENTER_VERTICAL);
                head.setMinimumHeight(NativeUi.dp(context, UiMetrics.ROW_HEIGHT));
                int inset = NativeUi.dp(context, UiMetrics.ROW_VERTICAL);
                head.setPaddingRelative(NativeUi.dp(context, UiMetrics.ROW_HORIZONTAL), inset, inset, inset);
                NativeUi.selectable(head, 0);
                item.addView(head, new LayoutParams(-1, -2));
                icon = ui.scriptIcon(head, 32);
                placeholder = ChromeUiIcon.scriptPlaceholder(context);
                LayoutParams iconLp = (LayoutParams) icon.getLayoutParams();
                iconLp.gravity = Gravity.CENTER_VERTICAL;
                iconLp.topMargin = 0;
                LinearLayout labels = new LinearLayout(context);
                labels.setOrientation(VERTICAL);
                head.addView(labels, new LayoutParams(0, -2, 1));
                titleView = ui.text(labels, "", UiMetrics.ROW_TITLE);
                titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                titleView.setPadding(0, 0, NativeUi.dp(context, 8), 0);
                titleView.setMaxLines(1);
                titleView.setEllipsize(TextUtils.TruncateAt.END);
                metaView = ui.secondary(labels, "");
                metaView.setTextSize(UiMetrics.CAPTION);
                metaView.setPadding(0, NativeUi.dp(context, 2), NativeUi.dp(context, 8), 0);
                metaView.setMaxLines(1);
                metaView.setEllipsize(TextUtils.TruncateAt.END);
                toggle = ui.material.toggle(context);
                toggle.setMinHeight(NativeUi.dp(context, UiMetrics.CONTROL_HEIGHT));
                head.addView(toggle, new LayoutParams(-2, -2));
            }

            void bind(ScriptStore.Entry e, int position) {
                UserScript script = e.script;
                ScriptUpdateController.UpdateState state = updater.stateFor(e);
                boolean available = state != null && state.check != null && state.check.available();
                ScriptUpdateController.InstallState install = updater.installFor(e);
                setPadding(0, position == 0 ? 0 : NativeUi.dp(context, UiMetrics.ROW_GAP), 0, 0);
                item.setBackground(NativeUi.groupedItemShape(context, NativeUi.groupSurface(context), position, getCount()));
                head.setOnClickListener(v -> {
                    expandedId = e.id.equals(expandedId) ? "" : e.id;
                    revealId = expandedId;
                    notifyDataSetChanged();
                });
                ui.icons.bind(icon, script, e.sourceUrl);
                if (icon.getDrawable() == null) {
                    icon.setImageDrawable(placeholder);
                    icon.setVisibility(VISIBLE);
                }
                titleView.setMaxLines(e.id.equals(expandedId) ? Integer.MAX_VALUE : 1);
                titleView.setText(script.name);
                String authorStr = script.values("author").isEmpty() ? "" : " · " + script.values("author").get(0);
                String version = "v" + ui.version(activity, script);
                String metaText = version + (e.sourceUrl.isEmpty() ? " · " + string(activity, R.string.script_local) : authorStr);
                boolean highlightMeta = false;
                if (install != null) { metaText = DiagnosticMessages.display(ModuleStrings.forHost(activity), install.message); highlightMeta = true; }
                else if (state != null && state.error != null) { metaText = string(activity, R.string.check_failed) + DiagnosticMessages.display(ModuleStrings.forHost(activity), state.error); }
                else if (available) {
                    metaText = version + " → v" + state.check.version + " · " + string(activity, R.string.update_available);
                    highlightMeta = true;
                }
                metaView.setMaxLines(e.id.equals(expandedId) ? Integer.MAX_VALUE : 1);
                metaView.setText(metaText);
                metaView.setTextColor(highlightMeta ? NativeUi.accent(context)
                        : NativeUi.color(context, android.R.attr.textColorSecondary));
                toggle.setOnCheckedChangeListener(null);
                toggle.setChecked(e.enabled);
                toggle.jumpDrawablesToCurrentState();
                toggle.setContentDescription(string(activity, R.string.enable_script) + script.name);
                toggle.setOnCheckedChangeListener((v, value) -> ui.attempt(context, () -> {
                    store.enable(e.id, value);
                    NativeUi.snackbar(view.root, (value ? string(activity, R.string.enabled) : string(activity, R.string.disabled_label)) + "「" + script.name + string(activity, R.string.reload_the_page_to_apply_label), null, null);
                }));
                if (item.getChildCount() > 1) item.removeViewAt(1);
                if (e.id.equals(expandedId)) {
                    View actions = drawer(e, available ? state.check : null, install != null && install.busy);
                    item.addView(actions, new LayoutParams(-1, -2));
                    if (e.id.equals(revealId)) {
                        revealId = null;
                        ListUi.reveal(actions, true);
                    }
                }
            }
        }

        private LinearLayout drawer(ScriptStore.Entry e, ScriptRemote.Check offer, boolean installing) {
            UserScript script = e.script;
            boolean available = offer != null;
            var strings = ModuleStrings.forHost(activity);
            LinearLayout drawer = new LinearLayout(context);
            drawer.setOrientation(LinearLayout.VERTICAL);
            drawer.setPadding(NativeScriptUi.dp(context, 14), 0,
                    NativeScriptUi.dp(context, 14), NativeScriptUi.dp(context, 12));

            View insetDivider = new View(context);
            insetDivider.setBackgroundColor(NativeUi.divider(context));
            LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, Math.max(1, NativeScriptUi.dp(context, 1)));
            divLp.setMarginStart(NativeScriptUi.dp(context, 2));
            divLp.setMarginEnd(NativeScriptUi.dp(context, 2));
            divLp.bottomMargin = NativeScriptUi.dp(context, 10);
            drawer.addView(insetDivider, divLp);

            if (!script.description.isEmpty()) {
                TextView desc = ui.secondary(drawer, script.description);
                desc.setTextSize(UiMetrics.SUPPORTING);
                desc.setLineSpacing(0f, 1.35f);
                desc.setMaxLines(3); desc.setEllipsize(TextUtils.TruncateAt.END);
                desc.setPadding(NativeScriptUi.dp(context, 2), 0, NativeScriptUi.dp(context, 2), NativeScriptUi.dp(context, 8));
            }
            if (!script.limitations.isEmpty()) {
                TextView lim = ui.secondary(drawer, string(activity, R.string.unsupported_label) + String.join("、", script.limitations));
                lim.setTextSize(UiMetrics.CAPTION);
                lim.setPadding(NativeScriptUi.dp(context, 2), 0, NativeScriptUi.dp(context, 2), NativeScriptUi.dp(context, 8));
            }

            String host = Uri.parse(e.sourceUrl).getHost();
            String origin = TextUtils.isEmpty(host) ? strings.getString(R.string.script_local) : host;
            String authors = String.join(", ", script.values("author"));
            TextView source = ui.secondary(drawer, authors.isEmpty() ? origin : authors + " · " + origin);
            source.setPaddingRelative(0, 0, 0, NativeUi.dp(context, 12));
            LinearLayout btnRow = ui.actions(drawer);
            Button detail = detailButton(btnRow);
            detail.setOnClickListener(v -> ui.attempt(context, () -> {
                Bundle args = ChromeSettingsPages.args("detail"); args.putString("scriptId", e.id);
                ui.pages.open(activity, args);
            }));
            int normal = NativeUi.color(context, android.R.attr.textColorSecondary);
            int label = installing ? R.string.updating : available ? R.string.update_script : R.string.reinstall_script;
            Button update = ui.iconAction(btnRow, "下载", strings.getString(label), () -> updater.installUpdate(e, offer));
            tintAction(update, available ? NativeUi.accent(context) : normal);
            update.setEnabled(!installing && (available || canReinstall(e)));
            Button edit = ui.iconAction(btnRow, "编辑", strings.getString(R.string.edit_script),
                    () -> openEditor(activity, e, script.source));
            tintAction(edit, normal);
            Button delete = ui.iconAction(btnRow, "删除", strings.getString(R.string.delete_script), () -> confirmDelete(e));
            tintAction(delete, NativeUi.error(context));
            return drawer;
        }

        private void tintAction(Button button, int color) {
            button.setForegroundTintList(NativeUi.enabledColors(color));
        }

        private Button detailButton(LinearLayout row) {
            Button button = ui.material.tonalButton(context);
            String label = string(activity, R.string.script_details_action);
            ChromeUiIcon icon = new ChromeUiIcon(context, "详情");
            int size = NativeUi.dp(context, UiMetrics.MENU_ICON);
            icon.setBounds(0, 0, size, size);
            icon.setTint(button.getCurrentTextColor());
            android.text.SpannableString text = new android.text.SpannableString("\uFFFC\u00A0\u00A0" + label);
            text.setSpan(new android.text.style.ImageSpan(icon, android.text.style.ImageSpan.ALIGN_CENTER),
                    0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            button.setText(text);
            button.setContentDescription(string(activity, R.string.details));
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            button.setSingleLine(false);
            button.setMinHeight(NativeUi.dp(context, UiMetrics.CONTROL_HEIGHT));
            int inset = NativeUi.dp(context, 8);
            button.setPaddingRelative(inset, inset, inset, inset);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            params.setMarginEnd(inset);
            row.addView(button, params);
            return button;
        }

        private boolean canReinstall(ScriptStore.Entry entry) {
            try {
                ScriptRemote.replacementUrl(entry.script, entry.sourceUrl);
                return true;
            } catch (IllegalArgumentException unavailable) {
                return false;
            }
        }

        private void confirmDelete(ScriptStore.Entry e) {
            UserScript script = e.script;
            var strings = ModuleStrings.forHost(activity);
            ui.confirmDanger(activity, string(activity, R.string.delete_script_label),
                    script.name + string(activity, R.string.reload_open_pages_to_stop_the_running_script), string(activity, R.string.delete), strings.getString(R.string.cancel), () -> {
                        final String deletedId = e.id;
                        final String deletedSource = script.source;
                        final boolean wasEnabled = e.enabled;
                        store.delete(deletedId); updater.forgetUpdate(deletedId);
                        if (deletedId.equals(expandedId)) expandedId = "";
                        page.refresh.run();
                        NativeUi.snackbar(view.root, string(activity, R.string.deleted_label) + script.name + "」", string(activity, R.string.undo), () -> ui.attempt(context, () -> {
                            store.save(deletedId, deletedSource, wasEnabled);
                            updater.updateSummary(); page.refresh.run();
                            NativeUi.snackbar(view.root, string(activity, R.string.restored) + script.name + "」", null, null);
                        }));
                    });
        }
    }

    private void addScriptOptions(Activity activity) {
        var strings = ModuleStrings.forHost(activity);
        Dialog dialog = ui.dialog(activity, strings.getString(R.string.add_script), false);
        Context ctx = dialog.getContext();
        LinearLayout layout = NativeUi.dialogContainer(ctx);
        layout.addView(NativeUi.dialogTitle(ctx, strings.getString(R.string.add_script), false), new LinearLayout.LayoutParams(-1, -2));
        TextView subtitle = NativeUi.dialogBody(ctx, strings.getString(R.string.add_method), false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = NativeScriptUi.dp(ctx, 4);
        layout.addView(subtitle, subLp);

        ScrollView scroll = NativeUi.boundedScroll(ctx, 0.56f);
        LinearLayout choices = new LinearLayout(ctx);
        choices.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(choices, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(-1, -2, 1);
        listLp.topMargin = NativeScriptUi.dp(ctx, 14);
        layout.addView(scroll, listLp);

        scriptOption(choices, 0, 4, "添加", strings.getString(R.string.create_script), strings.getString(R.string.create_hint),
                () -> { dialog.dismiss(); openEditor(activity, null, ""); });
        scriptOption(choices, 1, 4, "链接", strings.getString(R.string.import_url), strings.getString(R.string.import_url_hint),
                () -> { dialog.dismiss(); importUrl(activity); });
        scriptOption(choices, 2, 4, "文件", strings.getString(R.string.import_file), strings.getString(R.string.import_file_hint),
                () -> { dialog.dismiss(); transfers.selectFile(activity, BackupTransferController.IMPORT_SCRIPT); });
        scriptOption(choices, 3, 4, "搜索", strings.getString(R.string.browse_scripts), strings.getString(R.string.browse_hint), () -> {
            dialog.dismiss();
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://greasyfork.org/zh-CN"))
                    .setPackage(activity.getPackageName()));
        });

        LinearLayout footer = ui.actions(layout);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        ((LinearLayout.LayoutParams) footer.getLayoutParams()).topMargin = NativeScriptUi.dp(ctx, 18);
        Button cancel = ui.material.tonalButton(ctx);
        cancel.setText(strings.getString(R.string.cancel));
        cancel.setOnClickListener(view -> dialog.dismiss());
        footer.addView(cancel, new LinearLayout.LayoutParams(-2, -2));

        NativeUi.focusPageOnAttach(layout);
        NativeUi.presentDialog(activity, dialog, layout, NativeUi.DIALOG_WIDE);
    }

    private void scriptOption(LinearLayout parent, int index, int total,
            String iconName, String label, String detail, Runnable action) {
        Context ctx = parent.getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(NativeScriptUi.dp(ctx, 56));
        row.setPaddingRelative(NativeScriptUi.dp(ctx, 16), NativeScriptUi.dp(ctx, 12),
                NativeScriptUi.dp(ctx, 16), NativeScriptUi.dp(ctx, 12));
        row.setBackground(NativeUi.groupedItemShape(ctx, NativeUi.groupSurface(ctx), index, total));
        row.setClipToOutline(true);
        NativeUi.selectable(row, 0);
        row.setFocusable(true);
        row.setContentDescription(label + "，" + detail);

        ImageView iconView = new ImageView(ctx);
        ChromeUiIcon icon = new ChromeUiIcon(ctx, iconName);
        icon.setTint(NativeUi.accent(ctx));
        iconView.setImageDrawable(icon);
        iconView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                NativeScriptUi.dp(ctx, 22), NativeScriptUi.dp(ctx, 22));
        iconLp.setMarginEnd(NativeScriptUi.dp(ctx, 14));
        row.addView(iconView, iconLp);

        LinearLayout copy = new LinearLayout(ctx);
        copy.setOrientation(LinearLayout.VERTICAL);
        TextView titleView = new TextView(ctx);
        titleView.setText(label);
        titleView.setTextSize(UiMetrics.ROW_TITLE);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setTextColor(NativeUi.color(ctx, android.R.attr.textColorPrimary));
        copy.addView(titleView, new LinearLayout.LayoutParams(-1, -2));

        TextView detailView = new TextView(ctx);
        detailView.setText(detail);
        detailView.setTextSize(UiMetrics.CAPTION);
        detailView.setTextColor(NativeUi.color(ctx, android.R.attr.textColorSecondary));
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(-1, -2);
        detailLp.topMargin = NativeScriptUi.dp(ctx, 2);
        copy.addView(detailView, detailLp);
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));

        row.setOnClickListener(view -> ui.attempt(ctx, action));
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        if (index > 0) rowLp.topMargin = NativeScriptUi.dp(ctx, 2);
        parent.addView(row, rowLp);
    }

    private void importUrl(Activity activity) {
        Dialog dialog = ui.dialog(activity, string(activity, R.string.import_url), false);
        dialog.setCanceledOnTouchOutside(false);
        Context ctx = dialog.getContext();
        LinearLayout layout = NativeUi.dialogContainer(ctx);
        layout.addView(NativeUi.dialogTitle(ctx, string(activity, R.string.import_url), false), new LinearLayout.LayoutParams(-1, -2));
        TextView hint = NativeUi.dialogBody(ctx, string(activity, R.string.enter_a_direct_link_to_download_and_preview), false);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-1, -2);
        hintLp.topMargin = NativeScriptUi.dp(ctx, 4);
        layout.addView(hint, hintLp);

        final NativeUi.OutlinedField[] fieldRef = new NativeUi.OutlinedField[1];
        NativeUi.OutlinedField urlField = ui.material.outlinedField(
                ctx, string(activity, R.string.script_url_required), "https://…/script.user.js", string(activity, R.string.use_a_direct_https_or_http_user_js),
                true, string(activity, R.string.paste), () -> NativeUi.pasteToField(activity, fieldRef[0], false));
        fieldRef[0] = urlField;
        EditText url = urlField.input;
        layout.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        url.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        url.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(-1, -2);
        inputLp.topMargin = NativeScriptUi.dp(ctx, 16);
        layout.addView(urlField.root, inputLp);

        Runnable submit = () -> {
            try {
                String address = ScriptRemote.url(url.getText().toString().trim());
                ui.hideKeyboard(url);
                dialog.dismiss();
                downloadOnline(activity, address);
            } catch (IllegalArgumentException failure) {
                urlField.setError(failure.getMessage());
                url.requestFocus();
            }
        };
        url.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) { submit.run(); return true; }
            return false;
        });

        LinearLayout actions = ui.actions(layout);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        ((LinearLayout.LayoutParams) actions.getLayoutParams()).topMargin = NativeScriptUi.dp(ctx, 20);
        Button cancel = ui.material.tonalButton(ctx); cancel.setText(string(activity, R.string.cancel));
        cancel.setOnClickListener(v -> { ui.hideKeyboard(url); dialog.dismiss(); });
        actions.addView(cancel, new LinearLayout.LayoutParams(-2, -2));
        Button download = ui.material.button(ctx, true); download.setText(string(activity, R.string.download));
        download.setOnClickListener(v -> submit.run());
        LinearLayout.LayoutParams dlLp = new LinearLayout.LayoutParams(-2, -2);
        dlLp.setMarginStart(NativeScriptUi.dp(ctx, 8));
        actions.addView(download, dlLp);
        dialog.getWindow().getDecorView().setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        NativeUi.focusPageOnAttach(layout);
        NativeUi.presentDialog(activity, dialog, layout, NativeUi.DIALOG_WIDE);
    }

    /** New URL imports retain an M3 install preview, separate from one-tap updates. */
    void downloadOnline(Activity activity, String address) {
        Dialog existing = onlineInstalls.get(activity);
        if (existing != null && existing.isShowing()) return;
        Dialog progress = ui.dialog(activity, string(activity, R.string.download_script), false);
        progress.setCanceledOnTouchOutside(false);
        Context pCtx = progress.getContext();
        LinearLayout pLayout = NativeUi.dialogContainer(pCtx);

        LinearLayout header = new LinearLayout(pCtx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ProgressBar spinner = new android.widget.ProgressBar(pCtx);
        spinner.setIndeterminate(true);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(NativeUi.accent(pCtx)));
        spinner.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams spinLp = new LinearLayout.LayoutParams(
                NativeScriptUi.dp(pCtx, 28), NativeScriptUi.dp(pCtx, 28));
        spinLp.setMarginEnd(NativeScriptUi.dp(pCtx, 16));
        header.addView(spinner, spinLp);

        LinearLayout headerCopy = new LinearLayout(pCtx);
        headerCopy.setOrientation(LinearLayout.VERTICAL);
        headerCopy.addView(NativeUi.dialogTitle(pCtx, string(activity, R.string.downloading_script), false),
                new LinearLayout.LayoutParams(-1, -2));
        String host = java.net.URI.create(address).getHost();
        TextView hostView = NativeUi.dialogBody(pCtx, host == null ? address : host, false);
        hostView.setMaxLines(1);
        hostView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams hostLp = new LinearLayout.LayoutParams(-1, -2);
        hostLp.topMargin = NativeScriptUi.dp(pCtx, 2);
        headerCopy.addView(hostView, hostLp);
        header.addView(headerCopy, new LinearLayout.LayoutParams(0, -2, 1));
        pLayout.addView(header, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout pActions = ui.actions(pLayout);
        pActions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        ((LinearLayout.LayoutParams) pActions.getLayoutParams()).topMargin = NativeScriptUi.dp(pCtx, 20);
        Button cancelDownload = ui.material.tonalButton(pCtx);
        cancelDownload.setText(string(activity, R.string.cancel));
        cancelDownload.setOnClickListener(v -> progress.dismiss());
        pActions.addView(cancelDownload, new LinearLayout.LayoutParams(-2, -2));
        NativeUi.presentDialog(activity, progress, pLayout, NativeUi.DIALOG_COMPACT);

        Future<?> task = network.submit(() -> {
            try {
                UserScript parsed = remote.download(address);
                ui.main.post(() -> {
                    if (!progress.isShowing() || !ui.alive(activity)) return;
                    progress.dismiss();
                    ScriptStore.Entry previous = store.duplicate(parsed, null);
                    Dialog preview = showInstallPreview(activity, parsed, previous, address);
                    if (preview != null) {
                        onlineInstalls.put(activity, preview);
                        preview.setOnDismissListener(ignored -> onlineInstalls.remove(activity, preview));
                    }
                });
            } catch (Exception failure) {
                ui.main.post(() -> {
                    if (!progress.isShowing() || !ui.alive(activity)) return;
                    log.remoteFailure(ModuleLog.Source.SCRIPT, string(activity, R.string.could_not_download_online_script), address, failure);
                    progress.dismiss(); ui.fileError(activity, string(activity, R.string.download_failed), ScriptUpdateController.networkError(failure));
                });
            }
        });
        onlineInstalls.put(activity, progress);
        progress.setOnDismissListener(dialog -> {
            task.cancel(true); onlineInstalls.remove(activity, progress);
        });
    }

    private Dialog showInstallPreview(Activity activity, UserScript parsed, ScriptStore.Entry previous, String address) {
        if (!ui.alive(activity)) return null;
        boolean isUpdate = previous != null;
        String heading = isUpdate ? string(activity, R.string.update_userscript) : string(activity, R.string.install_userscript);
        Dialog dialog = ui.dialog(activity, heading, false);
        dialog.setCanceledOnTouchOutside(false);
        Context ctx = dialog.getContext();
        LinearLayout layout = NativeUi.dialogContainer(ctx);

        layout.addView(NativeUi.dialogTitle(ctx, heading, false), new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = NativeUi.boundedScroll(ctx, 0.56f);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, -2, 1);
        scrollLp.topMargin = NativeScriptUi.dp(ctx, 14);
        layout.addView(scroll, scrollLp);

        // 1. Script Identity Card
        LinearLayout hero = new LinearLayout(ctx);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(NativeUi.shape(ctx, NativeUi.groupSurface(ctx), 16));
        hero.setPaddingRelative(NativeScriptUi.dp(ctx, 14), NativeScriptUi.dp(ctx, 14),
                NativeScriptUi.dp(ctx, 14), NativeScriptUi.dp(ctx, 14));
        LinearLayout heroTop = new LinearLayout(ctx);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = ui.scriptIcon(heroTop, 40);
        ui.icons.bind(icon, parsed, address);
        LinearLayout heroCopy = new LinearLayout(ctx);
        heroCopy.setOrientation(LinearLayout.VERTICAL);
        TextView nameView = new TextView(ctx);
        nameView.setText(parsed.name);
        nameView.setTextSize(UiMetrics.INPUT);
        nameView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        nameView.setTextColor(NativeUi.color(ctx, android.R.attr.textColorPrimary));
        nameView.setMaxLines(2);
        nameView.setEllipsize(TextUtils.TruncateAt.END);
        heroCopy.addView(nameView, new LinearLayout.LayoutParams(-1, -2));

        String verText = isUpdate
                ? ui.version(activity, previous.script) + " → " + ui.version(activity, parsed)
                : ui.version(activity, parsed);
        String host = java.net.URI.create(address).getHost();
        String author = String.join("、", parsed.values("author"));
        String metaLine = verText + (host != null && !host.isEmpty() ? " · " + host : "");
        if (!author.isEmpty()) metaLine += " · " + author;
        TextView metaView = new TextView(ctx);
        metaView.setText(metaLine);
        metaView.setTextSize(UiMetrics.CAPTION);
        metaView.setTextColor(NativeUi.color(ctx, android.R.attr.textColorSecondary));
        metaView.setMaxLines(2);
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(-1, -2);
        metaLp.topMargin = NativeScriptUi.dp(ctx, 3);
        heroCopy.addView(metaView, metaLp);
        heroTop.addView(heroCopy, new LinearLayout.LayoutParams(0, -2, 1));
        hero.addView(heroTop, new LinearLayout.LayoutParams(-1, -2));

        if (!parsed.description.isEmpty()) {
            TextView desc = new TextView(ctx);
            desc.setText(parsed.description);
            desc.setTextSize(UiMetrics.SUPPORTING);
            desc.setLineSpacing(0f, 1.35f);
            desc.setTextColor(NativeUi.color(ctx, android.R.attr.textColorSecondary));
            LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(-1, -2);
            descLp.topMargin = NativeScriptUi.dp(ctx, 10);
            hero.addView(desc, descLp);
        }
        body.addView(hero, new LinearLayout.LayoutParams(-1, -2));

        // 2. Semantic Banners (limitations warning / update retention note)
        if (!parsed.limitations.isEmpty()) {
            TextView warn = new TextView(ctx);
            warn.setText(string(activity, R.string.unsupported_declarations_script_will_not_run) + String.join("、", parsed.limitations));
            warn.setTextSize(UiMetrics.SUPPORTING);
            warn.setLineSpacing(0f, 1.35f);
            warn.setTextColor(NativeUi.warning(ctx));
            warn.setBackground(NativeUi.shape(ctx, NativeUi.warningContainer(ctx), 14));
            warn.setPaddingRelative(NativeScriptUi.dp(ctx, 14), NativeScriptUi.dp(ctx, 10),
                    NativeScriptUi.dp(ctx, 14), NativeScriptUi.dp(ctx, 10));
            LinearLayout.LayoutParams warnLp = new LinearLayout.LayoutParams(-1, -2);
            warnLp.topMargin = NativeScriptUi.dp(ctx, 10);
            body.addView(warn, warnLp);
        }
        if (isUpdate) {
            TextView info = new TextView(ctx);
            info.setText(string(activity, R.string.updating_replaces_the_source_and_keeps_stored_data));
            info.setTextSize(UiMetrics.CAPTION);
            info.setLineSpacing(0f, 1.35f);
            info.setTextColor(NativeUi.color(ctx, android.R.attr.textColorSecondary));
            info.setBackground(NativeUi.shape(ctx, NativeUi.surfaceHighest(ctx), 14));
            info.setPaddingRelative(NativeScriptUi.dp(ctx, 14), NativeScriptUi.dp(ctx, 10),
                    NativeScriptUi.dp(ctx, 14), NativeScriptUi.dp(ctx, 10));
            LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(-1, -2);
            infoLp.topMargin = NativeScriptUi.dp(ctx, 10);
            body.addView(info, infoLp);
        }

        // 3. Structured Scope & Permissions Card
        LinearLayout detailsCard = new LinearLayout(ctx);
        detailsCard.setOrientation(LinearLayout.VERTICAL);
        detailsCard.setBackground(NativeUi.shape(ctx, NativeUi.groupSurface(ctx), 16));
        detailsCard.setPaddingRelative(NativeScriptUi.dp(ctx, 14), NativeScriptUi.dp(ctx, 12),
                NativeScriptUi.dp(ctx, 14), NativeScriptUi.dp(ctx, 12));
        LinearLayout.LayoutParams detailsLp = new LinearLayout.LayoutParams(-1, -2);
        detailsLp.topMargin = NativeScriptUi.dp(ctx, 10);

        List<String> matches = new ArrayList<>();
        matches.addAll(parsed.values("match"));
        matches.addAll(parsed.values("include"));
        addPreviewField(detailsCard, string(activity, R.string.match_patterns) + matches.size() + "）",
                matches.isEmpty() ? string(activity, R.string.none_label) : String.join("\n", matches), matches.size() > 4 ? 4 : Integer.MAX_VALUE);

        List<String> grants = parsed.values("grant");
        boolean noSpecialGrant = grants.isEmpty() || (grants.size() == 1 && "none".equals(grants.get(0)));
        addPreviewField(detailsCard, string(activity, R.string.script_permissions),
                noSpecialGrant ? string(activity, R.string.no_special_permissions_sandboxed) : String.join("、", grants), Integer.MAX_VALUE);

        if (!parsed.values("connect").isEmpty()) {
            addPreviewField(detailsCard, string(activity, R.string.network_hosts_connect),
                    String.join("、", parsed.values("connect")), Integer.MAX_VALUE);
        }
        int reqCount = parsed.values("require").size();
        int resCount = parsed.values("resource").size();
        if (reqCount > 0 || resCount > 0) {
            addPreviewField(detailsCard, string(activity, R.string.dependencies_and_resources),
                    string(activity, R.string.dependencies) + reqCount + string(activity, R.string.resources) + resCount + string(activity, R.string.items), Integer.MAX_VALUE);
        }
        body.addView(detailsCard, detailsLp);

        // 4. M3 Dialog Action Row
        LinearLayout actions = ui.actions(layout);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        ((LinearLayout.LayoutParams) actions.getLayoutParams()).topMargin = NativeScriptUi.dp(ctx, 20);
        Button cancel = ui.material.tonalButton(ctx);
        cancel.setText(string(activity, R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancel, new LinearLayout.LayoutParams(-2, -2));

        Button confirm = ui.material.button(ctx, true);
        boolean hasLimits = !parsed.limitations.isEmpty();
        confirm.setText(isUpdate ? (hasLimits ? string(activity, R.string.update_anyway) : string(activity, R.string.update_label)) : (hasLimits ? string(activity, R.string.install_anyway) : string(activity, R.string.install)));
        confirm.setOnClickListener(v -> {
            dialog.dismiss();
            String id;
            try {
                id = store.installOnline(previous, parsed.source, address);
            } catch (Exception failure) {
                log.remoteFailure(ModuleLog.Source.SCRIPT, string(activity, R.string.could_not_install_online_script), address, failure);
                ui.fileError(activity, string(activity, R.string.installation_failed), failure.getMessage());
                return;
            }
            updater.forget(id);
            ui.notifyUpdates();
            ui.toast(activity, string(activity, R.string.saved_reload_the_page_to_apply));
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(-2, -2);
        okLp.setMarginStart(NativeScriptUi.dp(ctx, 8));
        actions.addView(confirm, okLp);

        NativeUi.focusPageOnAttach(layout);
        NativeUi.presentDialog(activity, dialog, layout, NativeUi.DIALOG_WIDE);
        return dialog;
    }

    private void addPreviewField(LinearLayout parent, String label, String value, int collapsedLines) {
        Context ctx = parent.getContext();
        boolean first = parent.getChildCount() == 0;
        TextView title = new TextView(ctx);
        title.setText(label);
        title.setTextSize(UiMetrics.CAPTION);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setTextColor(NativeUi.color(ctx, android.R.attr.textColorSecondary));
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(-1, -2);
        if (!first) titleLp.topMargin = NativeScriptUi.dp(ctx, 10);
        parent.addView(title, titleLp);

        TextView text = new TextView(ctx);
        text.setText(value);
        text.setTextSize(UiMetrics.SUPPORTING);
        text.setLineSpacing(0f, 1.35f);
        text.setTextColor(NativeUi.color(ctx, android.R.attr.textColorPrimary));
        if (collapsedLines < Integer.MAX_VALUE) {
            text.setMaxLines(collapsedLines);
            text.setEllipsize(TextUtils.TruncateAt.END);
            text.setOnClickListener(v -> {
                boolean expanded = text.getMaxLines() != collapsedLines;
                text.setMaxLines(expanded ? collapsedLines : Integer.MAX_VALUE);
                text.setEllipsize(expanded ? TextUtils.TruncateAt.END : null);
            });
        }
        LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(-1, -2);
        valLp.topMargin = NativeScriptUi.dp(ctx, 2);
        parent.addView(text, valLp);
    }

    void openEditor(Activity activity, ScriptStore.Entry original, String source) {
        try {
            ScriptDraft draft = ScriptDraft.create(activity, source);
            android.os.Binder bridge = ScriptEditorBridge.create(activity, draft.contentFile());
            Bundle bridgeBundle = new Bundle();
            bridgeBundle.putBinder(ScriptEditorActivity.EXTRA_BRIDGE_KEY, bridge);
            Intent intent = new Intent()
                    .setClassName(BuildConfig.APPLICATION_ID, ScriptEditorActivity.class.getName())
                    .putExtra(ScriptEditorActivity.EXTRA_BRIDGE_BUNDLE, bridgeBundle)
                    .putExtra(ScriptEditorActivity.EXTRA_TOKEN, draft.token)
                    .putExtra(ScriptEditorActivity.EXTRA_TITLE, original != null ? original.script.name : ModuleStrings.forHost(activity).getString(io.github.chromix.R.string.install_script))
                    .putExtra(ScriptEditorActivity.EXTRA_LOCALES, activity.getResources().getConfiguration().getLocales().toLanguageTags())
                    .putExtra(ScriptEditorActivity.EXTRA_DARK, NativeUi.dark(activity));
            pendingEdits.put(activity, new EditRequest(draft, original, bridge));
            try {
                activity.startActivityForResult(intent, EDIT_SCRIPT);
                return;
            } catch (RuntimeException unavailable) {
                pendingEdits.remove(activity);
                // Fall back seamlessly to the in-process editor if the standalone Activity cannot start.
            }
            Bundle args = ChromeSettingsPages.args("editor");
            args.putString("draft", draft.token);
            if (original != null) args.putString("scriptId", original.id);
            ui.pages.open(activity, args);
        } catch (Exception failure) {
            scriptFailure(original, string(activity, R.string.could_not_launch_script_editor), failure);
            ui.fileError(activity, string(activity, R.string.could_not_open_editor), failure.getMessage());
        }
    }

    boolean handleEditResult(Activity activity, int request, int result, Intent data) {
        if (request != EDIT_SCRIPT) return false;
        EditRequest pending = pendingEdits.remove(activity);
        if (pending == null) return false;
        if (result != Activity.RESULT_OK) {
            pending.draft.delete();
            return true;
        }
        if (data == null || !pending.draft.token.equals(data.getStringExtra(ScriptEditorActivity.EXTRA_TOKEN))) {
            pending.draft.delete();
            ui.fileError(activity, string(activity, R.string.could_not_save), string(activity, R.string.could_not_verify_editor_response));
            return true;
        }
        try {
            String inline = data.getStringExtra(ScriptEditorActivity.RESULT_SAVED_INLINE);
            String content = inline != null ? inline : pending.draft.read();
            commitEditedScript(activity, pending.original, content, () -> {
                pending.draft.delete();
                ui.toast(activity, string(activity, R.string.saved_reload_the_page_to_apply));
                ui.notifyUpdates();
            }, message -> {
                pending.draft.delete();
                ui.fileError(activity, string(activity, R.string.could_not_save), message);
            });
        } catch (Exception failure) {
            pending.draft.delete();
            scriptFailure(pending.original, string(activity, R.string.could_not_read_saved_script), failure);
            ui.fileError(activity, string(activity, R.string.could_not_save), failure.getMessage());
        }
        return true;
    }

    private void commitEditedScript(Activity activity, ScriptStore.Entry original, String content,
            Runnable onSaved, Consumer<String> onError) {
        try {
            UserScript parsed = UserScript.parse(content);
            ScriptStore.Entry duplicate = store.duplicate(parsed, original == null ? null : original.id);
            Runnable save = () -> {
                try {
                    String id = original == null ? (duplicate == null ? null : duplicate.id) : original.id;
                    boolean enabled = original != null ? original.enabled : duplicate == null || duplicate.enabled;
                    store.save(id, content, enabled);
                } catch (Exception failure) {
                    scriptFailure(original == null ? duplicate : original, string(activity, R.string.could_not_save_script), failure);
                    onError.accept(failure.getMessage());
                    return;
                }
                onSaved.run();
            };
            if (original != null && duplicate != null) throw new IllegalArgumentException(string(activity, R.string.choose_a_different_name_or_namespace_a_script));
            String warning = duplicate == null ? "" : string(activity, R.string.this_will_update) + duplicate.script.name + "」。\n"
                    + string(activity, R.string.version_label_text) + ui.version(activity, duplicate.script) + " → " + ui.version(activity, parsed) + "\n"
                    + string(activity, R.string.keeps_the_current_enabled_state_and_site_settings);
            if (!parsed.limitations.isEmpty()) warning += string(activity, R.string.the_script_will_not_run_with_these_unsupported) + String.join("、", parsed.limitations);
            if (!warning.isEmpty()) ui.confirm(activity, string(activity, R.string.save_script), warning, string(activity, R.string.save), string(activity, R.string.cancel), save);
            else save.run();
        } catch (Exception failure) {
            scriptFailure(original, string(activity, R.string.script_validation_failed), failure);
            onError.accept(failure.getMessage());
        }
    }

    View buildFallbackEditor(ChromeSettingsPages.Page page) throws Exception {
        Activity activity = page.activity;
        ScriptStore.Entry original = page.args.containsKey("scriptId") ? store.find(page.args.getString("scriptId")) : null;
        if (page.args.containsKey("scriptId") && original == null) throw new IllegalStateException(string(activity, R.string.script_no_longer_exists_return_to_the_list));
        ScriptDraft draft = new ScriptDraft(activity, page.args.getString("draft"));
        String source = draft.original();
        LinearLayout layout = ui.pageLayout(activity); Context context = layout.getContext();
        ui.text(layout, string(activity, R.string.supports_match_include_exclude_and_run_at_including), 13);
        ScriptEditorBuffer buffer = new ScriptEditorBuffer(draft.read());
        int[] part = {Math.max(0, Math.min(page.args.getInt("part", 0), buffer.count() - 1))};
        EditText code = ui.material.input(context); code.setText(buffer.page(part[0])); code.setHint(string(activity, R.string.paste_the_complete_user_js_source_including_metadata));
        // Source is already retained in ScriptDraft; never also parcel the full Editable.
        code.setSaveEnabled(false); code.setFreezesText(false);
        code.setGravity(Gravity.TOP | Gravity.START); code.setTypeface(Typeface.MONOSPACE); code.setTextSize(UiMetrics.SUPPORTING);
        code.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (buffer.count() > 1) {
            TextView position = ui.secondary(layout, "");
            LinearLayout navigation = ui.actions(layout);
            Runnable retain = () -> buffer.replace(part[0], code.getText().toString());
            Runnable show = () -> {
                code.setText(buffer.page(part[0])); code.setSelection(0);
                position.setText(string(activity, R.string.source_section) + (part[0] + 1) + " / " + buffer.count() + string(activity, R.string.saves_the_entire_script));
            };
            ui.button(navigation, string(activity, R.string.previous_section), () -> { if (part[0] > 0) { retain.run(); part[0]--; show.run(); } });
            ui.button(navigation, string(activity, R.string.next_section), () -> { if (part[0] + 1 < buffer.count()) { retain.run(); part[0]++; show.run(); } });
            show.run();
        }
        layout.addView(code, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView error = ui.text(layout, "", 13);
        int cursor = Math.min(page.args.getInt("cursor", 0), code.length());
        code.setSelection(cursor);
        page.saveState = () -> {
            if (page.leaving) return;
            try {
                buffer.replace(part[0], code.getText().toString()); draft.write(buffer.source());
                page.args.putInt("part", part[0]); page.args.putInt("cursor", code.getSelectionStart());
            } catch (Exception failure) {
                scriptFailure(original, string(activity, R.string.could_not_save_script_draft), failure);
                error.setText(string(activity, R.string.could_not_save_draft) + failure.getMessage());
            }
        };
        LinearLayout editorActions = ui.actions(layout);
        ui.button(editorActions, string(activity, R.string.save), true, () -> {
            buffer.replace(part[0], code.getText().toString());
            commitEditedScript(activity, original, buffer.source(), () -> {
                draft.delete(); page.finish(); ui.toast(context, string(activity, R.string.saved_reload_the_page_to_apply));
            }, error::setText);
        });
        page.close = () -> {
            buffer.replace(part[0], code.getText().toString());
            if (buffer.source().equals(source)) { draft.delete(); page.finish(); return; }
            ui.confirmDanger(activity, string(activity, R.string.discard_prompt), "", string(activity, R.string.discard), string(activity, R.string.keep_editing), () -> { draft.delete(); page.finish(); });
        };
        ui.button(editorActions, string(activity, R.string.cancel), () -> page.close.run());
        return layout;
    }
}
