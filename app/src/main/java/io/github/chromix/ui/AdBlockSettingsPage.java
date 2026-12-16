package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;

/** AdBlock settings overview and quick allow-rule actions. */
final class AdBlockSettingsPage {
    private AdBlockSettingsPage() {}

    static View overview(NativeScriptUi ui, ChromeSettingsPages.Page page) {
        NativePreferences prefs = new NativePreferences(page, route -> ui.pages.open(page.activity, route));
        LinearLayout contents = prefs.contents;
        Context context = contents.getContext();
        LinearLayout overview = ui.card(contents);
        overview.setPadding(NativeScriptUi.dp(context, 20), NativeScriptUi.dp(context, 20),
                NativeScriptUi.dp(context, 20), NativeScriptUi.dp(context, 20));
        ui.secondary(overview, string(page.activity, R.string.status));
        TextView status = ui.text(overview, "", 24);
        status.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout metrics = ui.actions(overview);
        metrics.setPadding(0, NativeScriptUi.dp(context, 20), 0, 0);
        TextView[] values = new TextView[2];
        String[] labels = {string(page.activity, R.string.rule_count), string(page.activity, R.string.total_blocked)};
        for (int i = 0; i < labels.length; i++) {
            LinearLayout metric = new LinearLayout(context);
            metric.setOrientation(LinearLayout.VERTICAL);
            metric.setPaddingRelative(i == 0 ? 0 : NativeScriptUi.dp(context, 12), 0,
                    i == 0 ? NativeScriptUi.dp(context, 12) : 0, 0);
            metrics.addView(metric, new LinearLayout.LayoutParams(0, -2, 1));
            values[i] = ui.text(metric, "—", 28);
            values[i].setMaxLines(1);
            values[i].setAutoSizeTextTypeUniformWithConfiguration(12, 28, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            values[i].setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            values[i].setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
            ui.secondary(metric, labels[i]);
        }
        for (String[] entry : new String[][]{{string(page.activity, R.string.subscriptions), "adblock_subscriptions"},
                {string(page.activity, R.string.rules), "adblock_rules"}, {string(page.activity, R.string.sites), "adblock_sites"}}) {
            prefs.link(prefs.screen, entry[0], "", entry[1]);
        }
        java.text.NumberFormat numbers = java.text.NumberFormat.getIntegerInstance();
        page.refresh = () -> {
            if (!ui.alive(page.activity) || page.leaving) return;
            String state = ui.adblock.briefStatus(ModuleStrings.forHost(context));
            if (!TextUtils.equals(status.getText(), state)) status.setText(state);
            long[] counts = {ui.adblock.ruleCount(), ui.adblock.totalBlocked()};
            for (int i = 0; i < values.length; i++) {
                String value = counts[i] < 0 ? "—" : numbers.format(counts[i]);
                if (!TextUtils.equals(values[i].getText(), value)) values[i].setText(value);
                String description = labels[i] + "，" + (counts[i] < 0 ? string(page.activity, R.string.not_loaded) : value);
                if (!TextUtils.equals(values[i].getContentDescription(), description)) {
                    values[i].setContentDescription(description);
                }
            }
        };
        Runnable changed = () -> { if (page.active) page.refresh.run(); };
        prefs.root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                ui.adblock.observeStatus(changed);
                page.refresh.run();
            }
            @Override public void onViewDetachedFromWindow(View view) {
                ui.adblock.removeStatusObserver(changed);
            }
        });
        page.refresh.run();
        return prefs.root;
    }

    static void appendAllowRule(NativeScriptUi ui, Activity activity, View anchor, String rule) {
        try {
            JSONObject latest = ui.adblockConfig();
            String existing = latest.optString("customRules", "");
            for (String line : existing.split("\\R")) {
                if (line.trim().equalsIgnoreCase(rule)) {
                    if (anchor != null) NativeUi.snackbar(anchor, string(activity, R.string.allow_rule_already_exists) + rule, null, null);
                    else ui.toast(activity, string(activity, R.string.allow_rule_already_exists) + rule);
                    return;
                }
            }
            String next = existing.isEmpty() ? rule : (existing.endsWith("\n") ? existing + rule : existing + "\n" + rule);
            ui.adblock.save("customRules", next, latest.toString());
            if (anchor != null) {
                NativeUi.snackbar(anchor, string(activity, R.string.allowed) + rule, string(activity, R.string.undo), () -> removeRule(ui, activity, anchor, rule));
            } else {
                ui.toast(activity, string(activity, R.string.added_allow_rule) + rule + string(activity, R.string.reload_the_page_to_apply));
            }
        } catch (Exception failure) {
            ui.toast(activity, string(activity, R.string.could_not_add_allow_rule) + failure.getMessage());
        }
    }

    private static void removeRule(NativeScriptUi ui, Activity activity, View anchor, String rule) {
        try {
            JSONObject latest = ui.adblockConfig();
            String existing = latest.optString("customRules", "");
            StringBuilder kept = new StringBuilder();
            boolean removed = false;
            for (String line : existing.split("\\R")) {
                if (!removed && line.trim().equalsIgnoreCase(rule)) {
                    removed = true;
                    continue;
                }
                if (kept.length() > 0) kept.append('\n');
                kept.append(line);
            }
            if (!removed) return;
            ui.adblock.save("customRules", kept.toString(), latest.toString());
            if (anchor != null) NativeUi.snackbar(anchor, string(activity, R.string.removed_allow_rule) + rule, null, null);
        } catch (Exception failure) {
            ui.toast(activity, string(activity, R.string.could_not_undo) + failure.getMessage());
        }
    }
}
