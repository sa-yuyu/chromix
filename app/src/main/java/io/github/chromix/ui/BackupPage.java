// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;





import io.github.chromix.script.ScriptStore;
import io.github.chromix.core.BackupArchive;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.EnumSet;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** M3 Expressive Backup & Restore settings page + interactive restore preview dialog. */
final class BackupPage {
    final View root;
    private final Activity activity;
    private final Context context;
    private final NativeUi material;
    private final ScriptStore store;
    private final ChromeSettingsPages.Page page;
    private final TextView summaryView;
    private final java.util.concurrent.Executor files;
    private int overviewGeneration;

    BackupPage(ChromeSettingsPages.Page page, NativeUi material, ScriptStore store, java.util.concurrent.Executor files,
               Consumer<EnumSet<BackupArchive.Part>> onExport, Runnable onImport) {
        this.page = page;
        this.activity = page.activity;
        this.context = NativeUi.settingsContext(activity);
        this.material = material;
        this.store = store;
        this.files = files;

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(NativeUi.surface(context));
        scroll.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        scroll.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);

        LinearLayout contents = new LinearLayout(context);
        contents.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(contents, new ScrollView.LayoutParams(-1, -2));


        // 1. Data Overview Hero Card
        LinearLayout hero = new LinearLayout(context);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(NativeUi.shape(context, NativeUi.groupSurface(context), 20));
        hero.setPaddingRelative(dp(16), dp(16), dp(16), dp(12));
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(-1, -2);
        heroLp.bottomMargin = dp(16);

        hero.addView(label(context, string(activity, R.string.local_data), 17, true, primary(context)),
                new LinearLayout.LayoutParams(-1, -2));

        summaryView = label(context, "", 13, false, secondary(context));
        summaryView.setLineSpacing(0f, 1.3f);
        LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(-1, -2);
        sumLp.topMargin = dp(6);
        hero.addView(summaryView, sumLp);

        LinearLayout actions = new LinearLayout(context);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(10);

        Button exportBtn = material.compactPrimaryButton(context);
        exportBtn.setText(string(activity, R.string.export_backup));
        exportBtn.setOnClickListener(v -> {
            EnumSet<BackupArchive.Part> selected = selectedExportParts();
            if (selected.isEmpty()) {
                NativeUi.snackbar(v, string(activity, R.string.select_at_least_one_section_to_export), null, null);
                return;
            }
            onExport.accept(selected);
        });
        LinearLayout.LayoutParams expLp = new LinearLayout.LayoutParams(-2, -2);
        expLp.setMarginEnd(dp(8));
        actions.addView(exportBtn, expLp);

        Button importBtn = material.compactOutlinedButton(context);
        importBtn.setText(string(activity, R.string.restore_backup));
        importBtn.setOnClickListener(v -> onImport.run());
        actions.addView(importBtn, new LinearLayout.LayoutParams(-2, -2));

        hero.addView(actions, actLp);
        contents.addView(hero, heroLp);

        // 2. Export Scope Expressive Group
        TextView heading = label(context, string(activity, R.string.sections_to_export), 14, true, NativeUi.accent(context));
        heading.setPaddingRelative(dp(16), dp(4), dp(16), dp(8));
        heading.setAccessibilityHeading(true);
        contents.addView(heading, new LinearLayout.LayoutParams(-1, -2));

        BackupArchive.Part[] parts = BackupArchive.Part.values();
        LinearLayout group = new LinearLayout(context);
        group.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < parts.length; i++) {
            BackupArchive.Part part = parts[i];
            String desc = switch (part) {
                case USERSCRIPTS -> string(activity, R.string.script_source_stored_data_enabled_state_site_settings);
                case ADBLOCK -> string(activity, R.string.master_switch_custom_subscriptions_custom_rules_and_site);
                case CHROME -> string(activity, R.string.site_controls_menu_shortcuts_external_downloader_webrtc_and);
            };
            View row = buildCheckRow(context, partTitle(activity, part), desc,
                    page.args.getBoolean("backup_" + part.key, true), i, parts.length,
                    checked -> page.args.putBoolean("backup_" + part.key, checked));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
            if (i < parts.length - 1) rLp.bottomMargin = dp(2);
            group.addView(row, rLp);
        }
        LinearLayout.LayoutParams grpLp = new LinearLayout.LayoutParams(-1, -2);
        grpLp.bottomMargin = dp(14);
        contents.addView(group, grpLp);

        // 3. Subtle Footer Note
        TextView note = label(context,
                string(activity, R.string.export_a_timestamped_zip_with_a_manifest_when),
                12, false, secondary(context));
        note.setLineSpacing(0f, 1.35f);
        note.setPaddingRelative(dp(16), dp(2), dp(16), dp(8));
        contents.addView(note, new LinearLayout.LayoutParams(-1, -2));

        root = NativeScriptUi.settingsFrame(context, scroll,
                (left, right) -> contents.setPadding(left, dp(12), right, dp(20)));

        Runnable previousSave = page.saveState;
        page.saveState = () -> {
            previousSave.run();
            page.args.putInt("backup_scroll_y", scroll.getScrollY());
        };
        page.refresh = () -> {
            if (!page.leaving && !activity.isFinishing() && !activity.isDestroyed()) refreshOverview();
        };
        refreshOverview();
        scroll.post(() -> scroll.scrollTo(0, page.args.getInt("backup_scroll_y")));
    }

    private void refreshOverview() {
        int request = ++overviewGeneration;
        files.execute(() -> {
            ScriptStore.DataOverview result;
            try { result = store.dataOverview(); }
            catch (RuntimeException failed) { result = null; }
            ScriptStore.DataOverview snapshot = result;
            activity.runOnUiThread(() -> {
                if (request != overviewGeneration || page.leaving || activity.isFinishing() || activity.isDestroyed()) return;
                if (snapshot == null) summaryView.setText(string(activity, R.string.action_failed));
                else showOverview(snapshot);
            });
        });
    }

    private void showOverview(ScriptStore.DataOverview info) {
        String sizeText = info.scriptBytes() < 1024
                ? info.scriptBytes() + " B"
                : String.format(Locale.getDefault(), "%.1f KiB", info.scriptBytes() / 1024.0);
        StringBuilder text = new StringBuilder();
        text.append(info.scriptCount()).append(string(activity, R.string.userscripts_label));
        if (info.scriptCount() > 0) text.append(ModuleStrings.forHost(activity).getString(R.string.parenthesized_value, sizeText));
        text.append(" · ").append(info.subscriptionCount()).append(string(activity, R.string.custom_subscriptions_label));
        if (info.customRuleCount() > 0) text.append(" · ").append(info.customRuleCount()).append(string(activity, R.string.rules_label));
        if (info.disabledSiteCount() > 0) text.append(" · ").append(info.disabledSiteCount()).append(string(activity, R.string.site_exceptions));
        summaryView.setText(text.toString());
    }

    private EnumSet<BackupArchive.Part> selectedExportParts() {
        EnumSet<BackupArchive.Part> selected = EnumSet.noneOf(BackupArchive.Part.class);
        for (BackupArchive.Part part : BackupArchive.Part.values()) {
            if (page.args.getBoolean("backup_" + part.key, true)) selected.add(part);
        }
        return selected;
    }

    static String partTitle(Activity activity, BackupArchive.Part part) {
        return string(activity, switch (part) {
            case USERSCRIPTS -> R.string.userscripts;
            case ADBLOCK -> R.string.adblock;
            case CHROME -> R.string.chrome_settings;
        });
    }

    private static String partDetail(Activity activity, ScriptStore.BackupPreview preview, BackupArchive.Part part) {
        return switch (part) {
            case USERSCRIPTS -> ModuleStrings.forHost(activity).getString(R.string.backup_script_detail, preview.scriptCount);
            case CHROME -> string(activity, R.string.backup_chrome_detail);
            case ADBLOCK -> preview.subscriptionCount + string(activity, R.string.custom_subscriptions_label)
                    + (preview.customRuleCount == 0 ? "" : " · " + preview.customRuleCount + string(activity, R.string.rules_label))
                    + (preview.disabledSiteCount == 0 ? "" : " · " + preview.disabledSiteCount + string(activity, R.string.site_exceptions));
        };
    }

    static String exportFileName() {
        return BackupArchive.exportFileName();
    }

    static void showRestoreDialog(Activity activity, Dialog dialog, NativeUi material, ScriptStore.BackupPreview preview,
                                  BiConsumer<EnumSet<BackupArchive.Part>, ScriptStore.RestoreMode> onConfirm) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        dialog.setCanceledOnTouchOutside(false);
        Context ctx = dialog.getContext();

        LinearLayout box = NativeUi.dialogContainer(ctx);
        box.addView(NativeUi.dialogTitle(ctx, string(activity, R.string.restore_backup_label), false),
                new LinearLayout.LayoutParams(-1, -2));

        String meta = formatManifestMeta(activity, preview);
        if (!meta.isEmpty()) {
            TextView metaView = label(ctx, meta, 12, false, secondary(ctx));
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
            mLp.topMargin = dp(ctx, 4);
            box.addView(metaView, mLp);
        }

        // Mode Chips: Replace vs Merge
        final ScriptStore.RestoreMode[] mode = {ScriptStore.RestoreMode.REPLACE};
        LinearLayout modeRow = new LinearLayout(ctx);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(-1, -2);
        modeLp.topMargin = dp(ctx, 10);

        Button replaceChip = material.button(ctx, false);
        Button mergeChip = material.button(ctx, false);
        TextView modeHint = label(ctx, "", 12, false, secondary(ctx));
        modeHint.setLineSpacing(0f, 1.3f);

        Runnable syncMode = () -> {
            boolean isReplace = mode[0] == ScriptStore.RestoreMode.REPLACE;
            NativeUi.styleFilterChip(replaceChip, isReplace, string(activity, R.string.replace_label));
            NativeUi.styleFilterChip(mergeChip, !isReplace, string(activity, R.string.merge));
            modeHint.setText(isReplace
                    ? string(activity, R.string.replace_existing_data_in_the_selected_sections_other)
                    : string(activity, R.string.keep_existing_data_and_update_scripts_and_rules));
        };
        replaceChip.setOnClickListener(v -> { mode[0] = ScriptStore.RestoreMode.REPLACE; syncMode.run(); });
        mergeChip.setOnClickListener(v -> { mode[0] = ScriptStore.RestoreMode.MERGE; syncMode.run(); });
        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(-2, -2);
        c1.setMarginEnd(dp(ctx, 8));
        modeRow.addView(replaceChip, c1);
        modeRow.addView(mergeChip, new LinearLayout.LayoutParams(-2, -2));
        box.addView(modeRow, modeLp);

        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-1, -2);
        hintLp.topMargin = dp(ctx, 2);
        box.addView(modeHint, hintLp);

        // Available Sections inside the chosen backup
        EnumSet<BackupArchive.Part> available = preview.availableParts();
        EnumSet<BackupArchive.Part> chosen = EnumSet.copyOf(available);

        ScrollView scroll = NativeUi.boundedScroll(ctx, 0.42f);
        LinearLayout sectionBox = new LinearLayout(ctx);
        sectionBox.setOrientation(LinearLayout.VERTICAL);

        TextView securityBanner = label(ctx, "", 12, false, NativeUi.warning(ctx));
        securityBanner.setLineSpacing(0f, 1.3f);
        securityBanner.setBackground(NativeUi.shape(ctx, NativeUi.warningContainer(ctx), 14));
        securityBanner.setPaddingRelative(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));

        Button confirmBtn = material.compactPrimaryButton(ctx);
        confirmBtn.setText(string(activity, R.string.restore));

        Runnable syncSelection = () -> {
            confirmBtn.setEnabled(!chosen.isEmpty());
            int cookies = chosen.contains(BackupArchive.Part.USERSCRIPTS) ? preview.strippedHttpOnlyPermissions : 0;
            int incognito = chosen.contains(BackupArchive.Part.USERSCRIPTS) ? preview.strippedIncognitoPermissions : 0;
            int trusted = chosen.contains(BackupArchive.Part.ADBLOCK) ? preview.strippedTrustedSubscriptions : 0;
            String note = securityNote(ModuleStrings.forHost(activity)::getString, cookies, incognito, trusted);
            securityBanner.setText(note);
            securityBanner.setVisibility(note.isEmpty() ? View.GONE : View.VISIBLE);
        };

        BackupArchive.Part[] availableList = available.toArray(new BackupArchive.Part[0]);
        for (int i = 0; i < availableList.length; i++) {
            BackupArchive.Part part = availableList[i];
            View row = buildCheckRow(ctx, partTitle(activity, part), partDetail(activity, preview, part), true, i, availableList.length,
                    checked -> {
                        if (checked) chosen.add(part);
                        else chosen.remove(part);
                        syncSelection.run();
                    });
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
            if (i < availableList.length - 1) rLp.bottomMargin = dp(ctx, 2);
            sectionBox.addView(row, rLp);
        }

        LinearLayout.LayoutParams secLp = new LinearLayout.LayoutParams(-1, -2);
        secLp.topMargin = dp(ctx, 10);
        sectionBox.addView(securityBanner, secLp);

        scroll.addView(sectionBox, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(-1, -2);
        scLp.topMargin = dp(ctx, 10);
        box.addView(scroll, scLp);

        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(ctx, 12);

        Button cancelBtn = material.compactNeutralButton(ctx);
        cancelBtn.setText(string(activity, R.string.cancel));
        cancelBtn.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancelBtn, new LinearLayout.LayoutParams(-2, -2));

        confirmBtn.setOnClickListener(v -> {
            if (chosen.isEmpty()) return;
            EnumSet<BackupArchive.Part> copy = EnumSet.copyOf(chosen);
            ScriptStore.RestoreMode selectedMode = mode[0];
            dialog.dismiss();
            onConfirm.accept(copy, selectedMode);
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(-2, -2);
        okLp.setMarginStart(dp(ctx, 8));
        actions.addView(confirmBtn, okLp);
        box.addView(actions, actLp);

        syncMode.run();
        syncSelection.run();

        NativeUi.presentDialog(activity, dialog, box, NativeUi.DIALOG_WIDE);
    }

    static String securityNote(java.util.function.IntFunction<String> labeler, int cookies, int incognito, int trusted) {
        if (cookies + incognito + trusted == 0) return "";
        java.util.List<String> items = new java.util.ArrayList<>(3);
        if (cookies > 0) items.add(String.format(Locale.getDefault(), labeler.apply(R.string.backup_security_httponly), cookies));
        if (incognito > 0) items.add(String.format(Locale.getDefault(), labeler.apply(R.string.backup_security_incognito), incognito));
        if (trusted > 0) items.add(String.format(Locale.getDefault(), labeler.apply(R.string.backup_security_trusted), trusted));
        return String.format(Locale.getDefault(), labeler.apply(R.string.backup_security_note),
                String.join(labeler.apply(R.string.script_list_separator), items));
    }

    private static String formatManifestMeta(Activity activity, ScriptStore.BackupPreview preview) {
        StringBuilder sb = new StringBuilder();
        if (preview.exportedAt > 0) {
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy/M/d HH:mm", Locale.getDefault());
            sb.append(string(activity, R.string.backed_up_on)).append(fmt.format(new Date(preview.exportedAt)));
        }
        if (!preview.moduleVersion.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("chromix ").append(preview.moduleVersion);
        }
        return sb.toString();
    }

    private static View buildCheckRow(Context ctx, String title, String subtitle, boolean initial,
                                      int index, int total, Consumer<Boolean> onChange) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ctx, 56));
        row.setPaddingRelative(dp(ctx, 16), dp(ctx, 12), dp(ctx, 12), dp(ctx, 12));
        row.setBackground(NativeUi.groupedItemShape(ctx, NativeUi.groupSurface(ctx), index, total));
        row.setClipToOutline(true);
        NativeUi.selectable(row, index == 0 || index == total - 1 ? 20 : 5);

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.addView(label(ctx, title, 15, false, primary(ctx)),
                new LinearLayout.LayoutParams(-1, -2));
        TextView sub = label(ctx, subtitle, 12, false, secondary(ctx));
        sub.setLineSpacing(0f, 1.25f);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-1, -2);
        sLp.topMargin = dp(ctx, 2);
        textCol.addView(sub, sLp);

        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, -2, 1);
        cLp.setMarginEnd(dp(ctx, 10));
        row.addView(textCol, cLp);

        CheckBox box = new CheckBox(ctx);
        box.setChecked(initial);
        box.setMinHeight(dp(ctx, 48));
        box.setMinWidth(dp(ctx, 48));
        box.setButtonTintList(android.content.res.ColorStateList.valueOf(NativeUi.accent(ctx)));
        box.setClickable(false);
        box.setFocusable(false);
        row.addView(box, new LinearLayout.LayoutParams(-2, -2));

        row.setOnClickListener(v -> {
            boolean next = !box.isChecked();
            box.setChecked(next);
            onChange.accept(next);
        });
        return row;
    }

    private static TextView label(Context ctx, String text, int sizeSp, boolean medium, int color) {
        TextView view = new TextView(ctx);
        view.setText(text);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        if (medium) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private static int primary(Context ctx) { return NativeUi.color(ctx, android.R.attr.textColorPrimary); }
    private static int secondary(Context ctx) { return NativeUi.color(ctx, android.R.attr.textColorSecondary); }
    private int dp(int value) { return NativeUi.dp(context, value); }
    private static int dp(Context ctx, int value) { return NativeUi.dp(ctx, value); }
}
