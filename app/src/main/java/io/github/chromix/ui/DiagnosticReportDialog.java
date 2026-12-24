// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import io.github.chromix.R;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.FutureTask;

import static io.github.chromix.ui.ModuleStrings.string;

/** The options dialog stays underneath the preview so Back preserves the user's choices. */
final class DiagnosticReportDialog {
    private final NativeScriptUi ui;
    private final ChromeSettingsPages.Page page;
    private final Dialog options;
    private final CompoundButton network, scripts;
    private final Button preview;
    private FutureTask<DiagnosticReport> pending;
    private final Runnable timeout = () -> {
        if (pending != null) pending.cancel(false);
    };

    DiagnosticReportDialog(NativeScriptUi ui, ChromeSettingsPages.Page page) {
        this.ui = ui;
        this.page = page;
        options = page.dialog(string(page.activity, R.string.diagnostic_report_title));
        Context ctx = options.getContext();
        network = summarySwitch(ctx, ui.material, R.string.diagnostic_network_counts);
        scripts = summarySwitch(ctx, ui.material, R.string.diagnostic_script_counts);
        preview = ui.material.compactPrimaryButton(ctx);
        preview.setText(string(ctx, R.string.preview));
        preview.setOnClickListener(v -> prepare());
        options.setOnDismissListener(ignored -> {
            ui.main.removeCallbacks(timeout);
            if (pending != null) pending.cancel(false);
            pending = null;
        });
    }

    static CompoundButton summarySwitch(Context ctx, NativeUi material, int label) {
        var toggle = material.toggle(ctx);
        toggle.setText(string(ctx, label));
        toggle.setTextSize(UiMetrics.BODY);
        toggle.setSingleLine(false);
        toggle.setChecked(false);
        return toggle;
    }

    void show() {
        Context ctx = options.getContext();
        var body = NativeUi.boundedScroll(ctx, 0.56f);
        var content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(NativeUi.dialogTitle(ctx, string(ctx, R.string.diagnostic_report_title), false));
        var summary = NativeUi.dialogBody(ctx, string(ctx, R.string.diagnostic_report_summary), false);
        int gap = NativeUi.dp(ctx, 12);
        summary.setPadding(0, gap, 0, gap);
        content.addView(summary);
        content.addView(network, -1, -2);
        content.addView(scripts, -1, -2);
        body.addView(content, -1, -2);
        present(options, body, R.string.cancel, preview);
    }

    private void present(Dialog dialog, View body, int cancelLabel, Button action) {
        Context ctx = dialog.getContext();
        var box = NativeUi.dialogContainer(ctx);
        box.addView(body, new LinearLayout.LayoutParams(-1, -2, 1));
        var actions = NativeUi.dialogActions(ctx, true);
        var cancel = ui.material.compactNeutralButton(ctx);
        cancel.setText(string(ctx, cancelLabel));
        cancel.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancel);
        actions.addView(action);
        var params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = NativeUi.dp(ctx, 16);
        box.addView(actions, params);
        NativeUi.presentDialog(page.activity, dialog, box, NativeUi.DIALOG_WIDE);
    }

    private boolean current() {
        return options.isShowing() && !page.leaving && ui.alive(page.activity);
    }

    private void loading(boolean busy) {
        network.setEnabled(!busy);
        scripts.setEnabled(!busy);
        preview.setEnabled(!busy);
        preview.setText(string(page.activity, busy ? R.string.loading : R.string.preview));
    }

    private void prepare() {
        if (pending != null || !current()) return;
        boolean includeNetwork = network.isChecked(), includeScripts = scripts.isChecked();
        Context app = page.activity.getApplicationContext();
        String filter = DiagnosticReport.adBlock(ui.adblock);
        loading(true);
        pending = prepareTask(new WeakReference<>(this), ui, app, filter, includeNetwork, includeScripts);
        ui.main.postDelayed(timeout, 15_000);
        try {
            ui.runFile(pending);
        } catch (RuntimeException unavailable) {
            pending.cancel(false);
        }
    }

    // A queued file task can outlive its Activity, even after cancellation.
    private static FutureTask<DiagnosticReport> prepareTask(WeakReference<DiagnosticReportDialog> owner,
            NativeScriptUi ui, Context app, String filter, boolean network, boolean scripts) {
        return new FutureTask<>(() -> new DiagnosticReport(DiagnosticReport.environment(app, ui.store, filter),
                ui.log, network, scripts)) {
            @Override protected void done() {
                ui.post(() -> {
                    var target = owner.get();
                    if (target != null) target.completed(this);
                });
            }
        };
    }

    private void completed(FutureTask<DiagnosticReport> task) {
        if (task != pending) return;
        pending = null;
        ui.main.removeCallbacks(timeout);
        if (!current()) return;
        loading(false);
        DiagnosticReport report;
        try {
            report = task.get(); // done() has already run, including on cancellation.
        } catch (Exception unavailable) {
            ui.toast(page.activity, string(page.activity, R.string.diagnostic_report_failed));
            return;
        }

        Dialog dialog = page.dialog(string(page.activity, R.string.diagnostic_report_preview));
        Context ctx = dialog.getContext();
        var list = new ListView(ctx);
        list.setDivider(null);
        list.addHeaderView(NativeUi.dialogTitle(ctx, string(ctx, R.string.diagnostic_report_preview), false), null, false);
        list.setAdapter(new Lines(report.lines));
        var save = ui.material.compactPrimaryButton(ctx);
        save.setText(string(ctx, R.string.save));
        save.setOnClickListener(v -> {
            if (!current() || !dialog.isShowing()) return;
            try {
                if (ui.export(page.activity, report.text, "chromix-diagnostics.txt", "text/plain")) {
                    dialog.dismiss();
                    options.dismiss();
                }
            } catch (RuntimeException unavailable) {
                ui.toast(page.activity, string(ctx, R.string.export_failed));
            }
        });
        present(dialog, list, R.string.back, save);
    }

    // Layout only visible lines, even with a full timeline and large system fonts.
    private static final class Lines extends BaseAdapter {
        private final List<String> lines;

        Lines(List<String> lines) { this.lines = lines; }
        @Override public int getCount() { return lines.size(); }
        @Override public String getItem(int position) { return lines.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int position) { return false; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            var row = (TextView) recycled;
            if (row == null) {
                Context ctx = parent.getContext();
                row = new TextView(ctx);
                row.setSingleLine(false);
                row.setTextSize(UiMetrics.SUPPORTING);
                row.setTypeface(Typeface.MONOSPACE);
                row.setTextColor(NativeUi.color(ctx, android.R.attr.textColorPrimary));
                row.setTextDirection(View.TEXT_DIRECTION_LTR);
            }
            row.setText(getItem(position));
            return row;
        }
    }
}
