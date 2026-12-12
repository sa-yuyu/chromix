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
import android.widget.ProgressBar;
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

    private final class ManagerList {
        final LinearLayout layout, header, checkAction;
        final ListView list;
        final TextView empty;
        final EditText search;
        final ScriptRefreshLayout pull;
        final ProgressBar progress;
        final TextView updateStatus, updateHint;
        final Button updateAll;
        final View root;

        ManagerList(ChromeSettingsPages.Page page, String hint, String addLabel,
                Runnable add, Runnable check, Runnable updateAllAction) {
            Activity activity = page.activity;
            var strings = ModuleStrings.forHost(activity);
            layout = ui.pageLayout(activity); Context context = layout.getContext();
            NativeUi.focusPageOnAttach(layout);
            // Keep Chrome's inset on the content, so the scroll track can reach the page edge.
            layout.setPadding(0, NativeScriptUi.dp(context, 4), 0, 0);
            header = new LinearLayout(context); header.setOrientation(LinearLayout.VERTICAL);
            layout.addView(header, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout searchRow = ui.actions(header);
            search = ListUi.search(searchRow, ui.material, hint, page.args.getString("query", ""));
            ui.iconAction(searchRow, "+", addLabel, add);
            list = ListUi.list(context);
            list.setItemsCanFocus(true);
            pull = new ScriptRefreshLayout(list, NativeUi.accent(context));
            layout.addView(pull, new LinearLayout.LayoutParams(-1, 0, 1));
            LinearLayout scrollContent = new LinearLayout(context); scrollContent.setOrientation(LinearLayout.VERTICAL);
            list.addHeaderView(scrollContent, null, false);
            // Updates scroll away with the scripts; search and add remain in the fixed header.
            LinearLayout updateBar = ui.actions(scrollContent);
            updateBar.setPaddingRelative(NativeUi.dp(context, 16), 0, NativeUi.dp(context, 8), 0);
            updateBar.setBackground(NativeUi.shape(context, NativeUi.groupSurface(context), 20));
            ((LinearLayout.LayoutParams) updateBar.getLayoutParams()).topMargin = NativeScriptUi.dp(context, 8);
            progress = new ProgressBar(context);
            progress.setIndeterminateTintList(NativeUi.enabledColors(NativeUi.accent(context)));
            LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(
                    NativeScriptUi.dp(context, 20), NativeScriptUi.dp(context, 20));
            progressParams.setMarginEnd(NativeScriptUi.dp(context, 10)); updateBar.addView(progress, progressParams);
            checkAction = new LinearLayout(context); checkAction.setOrientation(LinearLayout.VERTICAL);
            checkAction.setGravity(Gravity.CENTER_VERTICAL); checkAction.setMinimumHeight(NativeScriptUi.dp(context, UiMetrics.CONTROL_HEIGHT));
            updateBar.addView(checkAction, new LinearLayout.LayoutParams(0, -2, 1));
            updateStatus = ui.text(checkAction, "", 14);
            updateStatus.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            updateStatus.setMaxLines(2); updateStatus.setEllipsize(TextUtils.TruncateAt.END);
            updateHint = ui.secondary(checkAction, strings.getString(R.string.pull_updates)); updateHint.setTextSize(UiMetrics.CAPTION);
            updateHint.setMaxLines(2); updateHint.setEllipsize(TextUtils.TruncateAt.END);
            ui.selectable(checkAction); checkAction.setOnClickListener(v -> ui.attempt(context, check));
            pull.onRefresh = check;
            updateAll = ui.compactAction(updateBar, "更新", strings.getString(R.string.update_all), updateAllAction);
            updateAll.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
            updateAll.setMinHeight(NativeUi.dp(context, UiMetrics.CONTROL_HEIGHT));
            scrollContent.setPadding(0, 0, 0, NativeUi.dp(context, 8));
            // ListView always has the update header, so an empty result lives in the footer.
            LinearLayout footer = new LinearLayout(context);
            footer.setOrientation(LinearLayout.VERTICAL);
            footer.setPadding(0, 0, 0, NativeUi.dp(context, 16));
            empty = ui.secondary(footer, "");
            empty.setTextSize(UiMetrics.ROW_TITLE);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(NativeUi.dp(context, 16), NativeUi.dp(context, 36),
                    NativeUi.dp(context, 16), NativeUi.dp(context, 36));
            list.addFooterView(footer, null, false);
            root = NativeScriptUi.settingsFrame(context, layout, (left, right) -> {
                header.setPadding(left, 0, right, 0);
                list.setPadding(left, 0, right, 0);
            });
            search.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                public void onTextChanged(CharSequence s, int start, int before, int count) { page.refresh.run(); }
                public void afterTextChanged(Editable value) {}
            });
            page.saveState = () -> page.args.putString("query", search.getText().toString());
        }
    }

    View buildManager(ChromeSettingsPages.Page page) {
        updater.prepareForDisplay();
        Activity activity = page.activity;
        var strings = ModuleStrings.forHost(activity);
        ManagerList view = new ManagerList(page, strings.getString(R.string.search_scripts), strings.getString(R.string.add_script),
                () -> addScriptOptions(activity), updater::checkUpdates, updater::installAllUpdates);

        final int[] filterMode = {Math.max(0, Math.min(2, page.args.getInt("script_filter", 0)))};
        ScriptRows rows = new ScriptRows(page, view);
        view.list.setAdapter(rows);
        LinearLayout chipRow = ListUi.filters(view.header, 2, 4);
        Button[] filterChips = new Button[3];
        for (int i = 0; i < filterChips.length; i++) {
            final int idx = i;
            Button chip = ListUi.chip(chipRow, ui.material);
            chip.setOnClickListener(v -> {
                if (filterMode[0] == idx) return;
                filterMode[0] = idx;
                page.refresh.run();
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
            view.pull.refreshing(checkingNow);
            view.progress.setVisibility(checkingNow || batchRunning ? View.VISIBLE : View.GONE);
            String status = updater.statusText();
            view.updateStatus.setText(status.isEmpty() ? strings.getString(R.string.script_update_check)
                    : DiagnosticMessages.display(strings, status));
            String hint = updater.hintText();
            view.updateHint.setText(DiagnosticMessages.display(strings, hint));
            view.updateHint.setVisibility(hint.isEmpty() ? View.GONE : View.VISIBLE);
            view.checkAction.setEnabled(!batchRunning);
            view.checkAction.setContentDescription(view.updateStatus.getText() + " · "
                    + (hint.isEmpty() ? strings.getString(R.string.pull_updates) : view.updateHint.getText()));
            view.updateAll.setEnabled(!checkingNow && !batchRunning && availableCount > 0);
            view.updateAll.setVisibility(availableCount > 0 || batchRunning ? View.VISIBLE : View.GONE);
            view.updateAll.setText(batchRunning ? strings.getString(R.string.updating) : strings.getString(R.string.update_all));
            view.updateAll.setContentDescription(batchRunning ? string(activity, R.string.updating_scripts) : string(activity, R.string.apply_all) + availableCount + string(activity, R.string.available_updates));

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

            view.empty.setVisibility(visible.isEmpty() ? View.VISIBLE : View.GONE);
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
            final ChromeUiIcon placeholder;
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
                placeholder = new ChromeUiIcon(context, "用户脚本");
                placeholder.setTint(NativeUi.color(context, android.R.attr.textColorSecondary));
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
                String metaText = "v" + ui.version(activity, script) + authorStr;
                boolean highlightMeta = false;
                if (install != null) { metaText = DiagnosticMessages.display(ModuleStrings.forHost(activity), install.message); highlightMeta = true; }
                else if (state != null && state.error != null) { metaText = string(activity, R.string.check_failed) + DiagnosticMessages.display(ModuleStrings.forHost(activity), state.error); }
                else if (available) { metaText = string(activity, R.string.update_available_label) + state.check.version + authorStr; highlightMeta = true; }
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

            LinearLayout btnRow = ui.actions(drawer);
            int gap = NativeScriptUi.dp(context, 2);
            int rowHeight = NativeScriptUi.dp(context, 48);
            Runnable installAction = () -> updater.installUpdate(e, offer);
            String updDesc = installing ? strings.getString(R.string.updating) : available ? string(activity, R.string.update_script) : string(activity, R.string.reinstall_script);

            Button updBtn = ui.material.connectedIconButton(context, "更新", updDesc, 0, 4, available ? 1 : 0);
            updBtn.setEnabled(!installing);
            updBtn.setOnClickListener(v -> ui.attempt(context, installAction));
            LinearLayout.LayoutParams updLp = new LinearLayout.LayoutParams(0, rowHeight, 1);
            updLp.setMarginEnd(gap);
            btnRow.addView(updBtn, updLp);

            Button editBtn = ui.material.connectedIconButton(context, "编辑", string(activity, R.string.edit_script), 1, 4, 0);
            editBtn.setOnClickListener(v -> ui.attempt(context, () -> openEditor(activity, e, script.source)));
            LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(0, rowHeight, 1);
            editLp.setMarginEnd(gap);
            btnRow.addView(editBtn, editLp);

            Button detailBtn = ui.material.connectedIconButton(context, "详情", string(activity, R.string.details), 2, 4, 0);
            detailBtn.setOnClickListener(v -> ui.attempt(context, () -> {
                Bundle args = ChromeSettingsPages.args("detail"); args.putString("scriptId", e.id);
                ui.pages.open(activity, args);
            }));
            LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(0, rowHeight, 1);
            detailLp.setMarginEnd(gap);
            btnRow.addView(detailBtn, detailLp);

            Button delBtn = ui.material.connectedIconButton(context, "删除", string(activity, R.string.delete_script), 3, 4, 2);
            delBtn.setOnClickListener(v -> ui.confirmDanger(activity, string(activity, R.string.delete_script_label),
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
                    }));
            btnRow.addView(delBtn, new LinearLayout.LayoutParams(0, rowHeight, 1));
            return drawer;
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
