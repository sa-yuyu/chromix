// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;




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

    BackupPage(ChromeSettingsPages.Page page, NativeUi material, ScriptStore store,
               Consumer<EnumSet<BackupArchive.Part>> onExport, Runnable onImport) {
        this.page = page;
        this.activity = page.activity;
        this.context = NativeUi.settingsContext(activity);
        this.material = material;
        this.store = store;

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

        hero.addView(label(context, "当前本地数据", 17, true, primary(context)),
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
        exportBtn.setText("导出备份");
        exportBtn.setOnClickListener(v -> {
            EnumSet<BackupArchive.Part> selected = selectedExportParts();
            if (selected.isEmpty()) {
                NativeUi.snackbar(v, "请至少勾选一项导出内容", null, null);
                return;
            }
            onExport.accept(selected);
        });
        LinearLayout.LayoutParams expLp = new LinearLayout.LayoutParams(-2, -2);
        expLp.setMarginEnd(dp(8));
        actions.addView(exportBtn, expLp);

        Button importBtn = material.compactOutlinedButton(context);
        importBtn.setText("恢复备份");
        importBtn.setOnClickListener(v -> onImport.run());
        actions.addView(importBtn, new LinearLayout.LayoutParams(-2, -2));

        hero.addView(actions, actLp);
        contents.addView(hero, heroLp);

        // 2. Export Scope Expressive Group
        TextView heading = label(context, "导出范围", 14, true, NativeUi.accent(context));
        heading.setPaddingRelative(dp(16), dp(4), dp(16), dp(8));
        heading.setAccessibilityHeading(true);
        contents.addView(heading, new LinearLayout.LayoutParams(-1, -2));

        BackupArchive.Part[] parts = BackupArchive.Part.values();
        LinearLayout group = new LinearLayout(context);
        group.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < parts.length; i++) {
            BackupArchive.Part part = parts[i];
            String desc = switch (part) {
                case USERSCRIPTS -> "源码、脚本数据、启用状态、站点开关与自定义排除规则；不备份浏览器 Cookie";
                case ADBLOCK -> "总开关、自定义订阅、自定义规则与站点例外（不含内置订阅）";
                case CHROME -> "网站控件与菜单快捷入口、外部下载器、WebRTC 与 QUIC";
            };
            View row = buildCheckRow(context, part.title, desc,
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
                "导出为分区 ZIP 文件（自动带时间戳与备份清单）；恢复时支持先选择文件预览包内清单，再按需勾选分区并选择「覆盖替换」或「合并导入」。解压上限 64 MiB。",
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
        ScriptStore.DataOverview info = store.dataOverview();
        String sizeText = info.scriptBytes() < 1024
                ? info.scriptBytes() + " B"
                : String.format(Locale.getDefault(), "%.1f KiB", info.scriptBytes() / 1024.0);
        StringBuilder text = new StringBuilder();
        text.append(info.scriptCount()).append(" 个用户脚本");
        if (info.scriptCount() > 0) text.append("（").append(sizeText).append("）");
        text.append(" · ").append(info.subscriptionCount()).append(" 个自定义订阅");
        if (info.customRuleCount() > 0) text.append(" · ").append(info.customRuleCount()).append(" 条规则");
        if (info.disabledSiteCount() > 0) text.append(" · ").append(info.disabledSiteCount()).append(" 个例外站点");
        summaryView.setText(text.toString());
    }

    private EnumSet<BackupArchive.Part> selectedExportParts() {
        EnumSet<BackupArchive.Part> selected = EnumSet.noneOf(BackupArchive.Part.class);
        for (BackupArchive.Part part : BackupArchive.Part.values()) {
            if (page.args.getBoolean("backup_" + part.key, true)) selected.add(part);
        }
        return selected;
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
        box.addView(NativeUi.dialogTitle(ctx, "恢复数据备份", false),
                new LinearLayout.LayoutParams(-1, -2));

        String meta = formatManifestMeta(preview);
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
            NativeUi.styleFilterChip(replaceChip, isReplace, "覆盖替换");
            NativeUi.styleFilterChip(mergeChip, !isReplace, "合并导入");
            modeHint.setText(isReplace
                    ? "清空并替换所选分区中的现有数据；未勾选分区保持原样。"
                    : "保留现有脚本与规则，按同名/同源合并更新或新增。");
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
        securityBanner.setBackground(NativeUi.shape(ctx, NativeUi.warningContainer(ctx), 12));
        securityBanner.setPaddingRelative(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));

        Button confirmBtn = material.compactPrimaryButton(ctx);
        confirmBtn.setText("恢复");

        Runnable syncSelection = () -> {
            confirmBtn.setEnabled(!chosen.isEmpty());
            String note = preview.strippedSecurityNote(chosen);
            securityBanner.setText(note);
            securityBanner.setVisibility(note.isEmpty() ? View.GONE : View.VISIBLE);
        };

        BackupArchive.Part[] availableList = available.toArray(new BackupArchive.Part[0]);
        for (int i = 0; i < availableList.length; i++) {
            BackupArchive.Part part = availableList[i];
            View row = buildCheckRow(ctx, part.title, preview.partDetail(part), true, i, availableList.length,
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
        cancelBtn.setText("取消");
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

        NativeUi.presentDialog(activity, dialog, box, 440);
    }

    private static String formatManifestMeta(ScriptStore.BackupPreview preview) {
        StringBuilder sb = new StringBuilder();
        if (preview.exportedAt > 0) {
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy/M/d HH:mm", Locale.getDefault());
            sb.append("备份于 ").append(fmt.format(new Date(preview.exportedAt)));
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
