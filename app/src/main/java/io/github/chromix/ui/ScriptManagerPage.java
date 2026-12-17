package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;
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
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Userscript management list, URL/file import flows, and script editor bridge. */
final class ScriptManagerPage {
    static final int EDIT_SCRIPT = 28744;

    private final NativeScriptUi ui;
    private final ScriptStore store;
    private final ScriptUpdateController updater;
    private final BackupTransferController transfers;
    private final ModuleLog log;
    private final ScriptEditorController editor;
    private final ScriptInstallController installs;

    ScriptManagerPage(NativeScriptUi ui, ScriptStore store, ScriptUpdateController updater,
            BackupTransferController transfers, ScriptRemote remote, ExecutorService network, ModuleLog log) {
        this.ui = ui;
        this.store = store;
        this.updater = updater;
        this.transfers = transfers;
        this.log = log;
        editor = new ScriptEditorController(ui, store, log);
        installs = new ScriptInstallController(ui, store, updater, remote, network, log);
    }

    void destroy(Activity activity) {
        installs.destroy(activity);
        editor.destroy(activity);
    }

    private void menuButton(LinearLayout row, Icon glyph, int label, Consumer<View> show) {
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
            ChromeUiIcon loupe = new ChromeUiIcon(context, Icon.SEARCH);
            loupe.setTint(NativeUi.color(context, android.R.attr.textColorSecondary));
            search.setCompoundDrawablesRelativeWithIntrinsicBounds(loupe, null, null, null);
            search.setCompoundDrawablePadding(NativeUi.dp(context, 8));
            ui.iconAction(searchRow, Icon.ADD, strings.getString(R.string.add_script), () -> addScriptOptions(activity));
            menuButton(searchRow, Icon.MORE, R.string.script_list_actions, anchor -> {
                AnchoredMenu menu = new AnchoredMenu(anchor);
                if (updater.isBatchRunning()) {
                    NativeUi.snackbar(anchor, DiagnosticMessages.display(strings, updater.statusText()), null, null);
                    return;
                }
                boolean checking = updater.isChecking();
                menu.add(checking ? Icon.CLOSE : Icon.CHECK_UPDATES, strings.getString(checking
                        ? R.string.script_stop_check : R.string.script_update_check), false, () -> {
                    if (checking == updater.isChecking() && !updater.isBatchRunning()) updater.checkUpdates();
                });
                if (!checking && updater.availableCount() > 0) {
                    menu.add(Icon.DOWNLOAD, strings.getString(R.string.update_all), false, updater::installAllUpdates);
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
        menuButton(filters, Icon.SORT, R.string.script_sort, anchor -> {
            AnchoredMenu menu = new AnchoredMenu(anchor);
            for (int i = 0; i < sorts.length; i++) {
                int order = i;
                menu.add(page.args.getInt("script_sort") == i ? Icon.SAVE : Icon.SORT, strings.getString(sorts[i]), false, () -> {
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
                    if (!e.script.displayName(ModuleStrings.locale(activity)).toLowerCase(Locale.ROOT).contains(query)
                            && !e.script.name.toLowerCase(Locale.ROOT).contains(query) && !author.contains(query)) continue;
                }
                visible.add(e);
            }

            switch (page.args.getInt("script_sort")) {
                case 1 -> {
                    java.text.Collator collator = java.text.Collator.getInstance(strings.getConfiguration().getLocales().get(0));
                    visible.sort((a, b) -> collator.compare(a.script.displayName(ModuleStrings.locale(activity)), b.script.displayName(ModuleStrings.locale(activity))));
                }
                case 2 -> visible.sort((a, b) -> Long.compare(b.updatedAt, a.updatedAt));
            }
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
                titleView.setText(script.displayName(ModuleStrings.locale(activity)));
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
                toggle.setContentDescription(string(activity, R.string.enable_script) + script.displayName(ModuleStrings.locale(activity)));
                toggle.setOnCheckedChangeListener((v, value) -> ui.attempt(context, () -> {
                    store.enable(e.id, value);
                    NativeUi.snackbar(view.root, (value ? string(activity, R.string.enabled) : string(activity, R.string.disabled_label)) + "「" + script.displayName(ModuleStrings.locale(activity)) + string(activity, R.string.reload_the_page_to_apply_label), null, null);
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

            if (!script.displayDescription(ModuleStrings.locale(activity)).isEmpty()) {
                TextView desc = ui.secondary(drawer, script.displayDescription(ModuleStrings.locale(activity)));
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
            int normal = NativeUi.color(context, android.R.attr.textColorSecondary);
            drawerAction(btnRow, Icon.DETAILS, R.string.details, normal, () -> {
                Bundle args = ChromeSettingsPages.args("detail"); args.putString("scriptId", e.id);
                ui.pages.open(activity, args);
            });
            int label = installing ? R.string.updating : available ? R.string.update_script : R.string.reinstall_script;
            Button update = drawerAction(btnRow, Icon.DOWNLOAD, label, available ? NativeUi.accent(context) : normal,
                    () -> updater.installUpdate(e, offer));
            update.setEnabled(!installing && (available || canReinstall(e)));
            drawerAction(btnRow, Icon.EDIT, R.string.edit_script, normal, () -> openEditor(activity, e, script.source));
            drawerAction(btnRow, Icon.DELETE, R.string.delete_script, NativeUi.error(context), () -> confirmDelete(e));
            return drawer;
        }

        private Button drawerAction(LinearLayout row, Icon icon, int label, int color, Runnable action) {
            Button button = ui.iconAction(row, icon, string(activity, label), action);
            button.setForegroundTintList(NativeUi.enabledColors(color));
            button.setLayoutParams(new LinearLayout.LayoutParams(0, NativeUi.dp(context, UiMetrics.CONTROL_HEIGHT), 1));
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
                    script.displayName(ModuleStrings.locale(activity)) + string(activity, R.string.reload_open_pages_to_stop_the_running_script), string(activity, R.string.delete), strings.getString(R.string.cancel), () -> {
                        String name = script.displayName(ModuleStrings.locale(activity));
                        String id = e.id;
                        ui.runFile(() -> {
                            try {
                                ScriptStore.DeletedScript deleted = store.deleteForUndo(id);
                                ui.post(() -> {
                                    updater.forgetUpdate(id);
                                    if (id.equals(expandedId)) expandedId = "";
                                    ui.notifyUpdates();
                                    SnackbarOverlay.show(view.root, string(activity, R.string.deleted_label) + name + "」",
                                            string(activity, R.string.undo), () -> undoDelete(deleted, name),
                                            () -> releaseUndo(deleted, id));
                                });
                            } catch (RuntimeException failure) { deletionError(R.string.could_not_delete, failure); }
                        });
                    });
        }

        private void releaseUndo(ScriptStore.DeletedScript deleted, String id) {
            if (ui.isClosed()) return;
            ui.runFile(() -> {
                try { deleted.close(); }
                catch (RuntimeException failure) {
                    log.failure(ModuleLog.Source.SCRIPT, id, string(activity, R.string.could_not_delete), "", failure);
                }
            });
        }

        private void undoDelete(ScriptStore.DeletedScript deleted, String name) {
            ui.runFile(() -> {
                try (deleted) {
                    deleted.restore();
                    ui.post(() -> {
                        updater.updateSummary();
                        ui.notifyUpdates();
                        NativeUi.snackbar(view.root, string(activity, R.string.restored) + name + "」", null, null);
                    });
                } catch (RuntimeException failure) { deletionError(R.string.restore_failed, failure); }
            });
        }

        private void deletionError(int title, RuntimeException failure) {
            ui.post(() -> ui.fileError(activity, string(activity, title),
                    DiagnosticMessages.display(ModuleStrings.forHost(activity), failure.getMessage())));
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

        scriptOption(choices, 0, 4, Icon.ADD, strings.getString(R.string.create_script), strings.getString(R.string.create_hint),
                () -> { dialog.dismiss(); openEditor(activity, null, ""); });
        scriptOption(choices, 1, 4, Icon.LINK, strings.getString(R.string.import_url), strings.getString(R.string.import_url_hint),
                () -> { dialog.dismiss(); importUrl(activity); });
        scriptOption(choices, 2, 4, Icon.FILE, strings.getString(R.string.import_file), strings.getString(R.string.import_file_hint),
                () -> { dialog.dismiss(); transfers.selectFile(activity, BackupTransferController.IMPORT_SCRIPT); });
        scriptOption(choices, 3, 4, Icon.SEARCH, strings.getString(R.string.browse_scripts), strings.getString(R.string.browse_hint), () -> {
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
            Icon iconName, String label, String detail, Runnable action) {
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
        installs.downloadOnline(activity, address);
    }

    void openEditor(Activity activity, ScriptStore.Entry original, String source) {
        editor.openEditor(activity, original, source);
    }

    boolean handleEditResult(Activity activity, int request, int result, Intent data) {
        return editor.handleEditResult(activity, request, result, data);
    }

    View buildFallbackEditor(ChromeSettingsPages.Page page) throws Exception {
        return editor.buildFallbackEditor(page);
    }
}
