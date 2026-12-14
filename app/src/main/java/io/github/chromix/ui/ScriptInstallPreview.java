package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.script.UserScript;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

final class ScriptInstallPreview {
    private final NativeScriptUi ui;

    ScriptInstallPreview(NativeScriptUi ui) {
        this.ui = ui;
    }

    Dialog show(Activity activity, UserScript parsed, ScriptStore.Entry previous, String address, Runnable install) {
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
        nameView.setText(parsed.displayName(ModuleStrings.locale(activity)));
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
        String separator = string(activity, R.string.script_list_separator);
        String author = String.join(separator, parsed.values("author"));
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

        if (!parsed.displayDescription(ModuleStrings.locale(activity)).isEmpty()) {
            TextView desc = new TextView(ctx);
            desc.setText(parsed.displayDescription(ModuleStrings.locale(activity)));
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
            warn.setText(string(activity, R.string.unsupported_declarations_script_will_not_run) + String.join(separator, parsed.limitations));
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
        addPreviewField(detailsCard, ModuleStrings.forHost(activity).getString(R.string.match_patterns, matches.size()),
                matches.isEmpty() ? string(activity, R.string.none_label) : String.join("\n", matches), matches.size() > 4 ? 4 : Integer.MAX_VALUE);

        List<String> grants = parsed.values("grant");
        boolean noSpecialGrant = grants.isEmpty() || (grants.size() == 1 && "none".equals(grants.get(0)));
        addPreviewField(detailsCard, string(activity, R.string.script_permissions),
                noSpecialGrant ? string(activity, R.string.no_special_permissions_sandboxed) : String.join(separator, grants), Integer.MAX_VALUE);

        if (!parsed.values("connect").isEmpty()) {
            addPreviewField(detailsCard, string(activity, R.string.network_hosts_connect),
                    String.join(separator, parsed.values("connect")), Integer.MAX_VALUE);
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
            install.run();
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(-2, -2);
        okLp.setMarginStart(NativeScriptUi.dp(ctx, 8));
        actions.addView(confirm, okLp);

        NativeUi.focusPageOnAttach(layout);
        return NativeUi.presentDialog(activity, dialog, layout, NativeUi.DIALOG_WIDE) ? dialog : null;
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
}
