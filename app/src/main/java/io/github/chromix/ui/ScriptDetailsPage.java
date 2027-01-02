// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;



import io.github.chromix.script.ScriptDetails;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.script.UserScript;
import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/** M3 Expressive script details page extracted from NativeScriptUi. */
final class ScriptDetailsPage {
    final View root;
    private final NativeScriptUi ui;

    ScriptDetailsPage(NativeScriptUi ui, ChromeSettingsPages.Page page) {
        this.ui = ui;
        Activity activity = page.activity;
        Context context = NativeUi.settingsContext(activity);

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setFocusableInTouchMode(true);
        scroll.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        scroll.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        scroll.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        scroll.setBackgroundColor(NativeUi.surface(context));

        LinearLayout contents = ui.column(context);
        scroll.addView(contents);

        // 1. Heading card (icon, title, author, description, Edit / Export)
        LinearLayout heading = ui.detailGroup(contents);
        LinearLayout titleRow = ui.actions(heading);
        ImageView icon = ui.scriptIcon(titleRow, 40);
        LinearLayout titleLabels = ui.column(context);
        titleLabels.setPadding(0, 0, 0, 0);
        titleRow.addView(titleLabels, new LinearLayout.LayoutParams(0, -2, 1));
        TextView name = ui.text(titleLabels, "", 18);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        makeSelectable(name);
        TextView authorName = ui.secondary(titleLabels, "");
        makeSelectable(authorName);
        ui.iconAction(titleRow, Icon.EDIT, string(page.activity, R.string.edit_script), () -> {
            ScriptStore.Entry entry = detailEntry(page);
            ui.openEditor(activity, entry, entry.script.source);
        });
        ui.iconAction(titleRow, Icon.EXPORT, string(page.activity, R.string.export_script), () ->
                ui.export(activity, detailEntry(page).script.source, "userscript.user.js", "text/javascript"));
        TextView description = ui.secondary(heading, "");
        description.setLineSpacing(0f, 1.35f);
        makeSelectable(description);
        heading.setPadding(NativeUi.dp(context, 16), NativeUi.dp(context, 14),
                NativeUi.dp(context, 16), NativeUi.dp(context, 14));

        // 2. Version & Size
        LinearLayout info = ui.detailGroup(contents);
        TextView versionRow = detailRow(info, string(page.activity, R.string.version_label), null);
        TextView updated = ui.secondary((LinearLayout) versionRow.getParent(), "");
        updated.setTextSize(12);
        updated.setPadding(0, NativeUi.dp(context, 2), 0, 0);
        makeSelectable(updated);
        TextView size = detailRow(info, string(page.activity, R.string.size), null);
        detailRow(info, string(activity, R.string.script_log), () -> {
            ScriptStore.Entry entry = detailEntry(page);
            var args = ChromeSettingsPages.args("script_log");
            args.putString("script_id", entry.id);
            args.putString("script_name", entry.script.displayName(ModuleStrings.locale(activity)));
            ui.pages.open(activity, args);
        });

        // 3. Related Links
        LinearLayout related = ui.detailGroup(contents);
        related.setPadding(NativeUi.dp(context, 16), NativeUi.dp(context, 8),
                NativeUi.dp(context, 16), NativeUi.dp(context, 4));
        ui.text(related, string(page.activity, R.string.related_links), 14);
        LinearLayout links = ui.column(context);
        links.setPadding(0, 0, 0, 0);
        related.addView(links);

        // 4. Custom Exclusions
        LinearLayout exclusions = ui.detailGroup(contents);
        exclusions.setPadding(NativeUi.dp(context, 16), NativeUi.dp(context, 4),
                NativeUi.dp(context, 8), NativeUi.dp(context, 12));
        LinearLayout exclusionHeader = ui.actions(exclusions);
        TextView exclusionCount = ui.text(exclusionHeader, string(page.activity, R.string.custom_exclusions), 14);
        exclusionCount.setAccessibilityHeading(true);
        exclusionCount.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        Runnable exclusionsChanged = () -> {
            page.refresh.run();
            NativeUi.snackbar(scroll, string(page.activity, R.string.saved_reload_the_page_to_apply), null, null);
        };
        ui.iconAction(exclusionHeader, Icon.ADD, string(page.activity, R.string.add_exclusion), () ->
                ui.editExclusion(activity, detailEntry(page).id, null, exclusionsChanged));
        LinearLayout exclusionList = new LinearLayout(context);
        exclusionList.setOrientation(LinearLayout.VERTICAL);
        exclusions.addView(exclusionList);

        // 5. Scope (Sites & Features)
        LinearLayout scope = ui.detailGroup(contents);
        TextView sites = detailRow(scope, string(page.activity, R.string.site), null);
        TextView features = detailRow(scope, string(page.activity, R.string.features_label), null);

        // 6. Download URL
        LinearLayout metadata = ui.detailGroup(contents);

        // 7. Script Permissions (GM_cookie HttpOnly)
        LinearLayout permissions = ui.detailGroup(contents);
        permissions.setPadding(NativeUi.dp(context, 16), NativeUi.dp(context, 8),
                NativeUi.dp(context, 12), NativeUi.dp(context, 12));
        ui.text(permissions, string(page.activity, R.string.script_permissions), 14);
        LinearLayout permissionRow = new LinearLayout(context);
        permissionRow.setGravity(Gravity.CENTER_VERTICAL);
        permissionRow.setMinimumHeight(NativeUi.dp(context, 48));
        NativeUi.selectable(permissionRow, 12);
        TextView permissionLabel = ui.text(permissionRow, string(page.activity, R.string.allow_this_script_to_access_httponly_cookies), 16);
        permissionLabel.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        CompoundButton httpOnly = ui.material.toggle(context);
        httpOnly.setContentDescription(string(page.activity, R.string.allow_this_script_to_access_httponly_cookies));
        httpOnly.setMinHeight(NativeUi.dp(context, 48));
        NativeUi.makeCheckable(permissionRow, httpOnly);
        permissionRow.addView(httpOnly);
        permissions.addView(permissionRow);
        TextView permissionHint = ui.secondary(permissions, "");
        permissionRow.setOnClickListener(view -> httpOnly.toggle());
        CompoundButton.OnCheckedChangeListener permissionChange = (view, enabled) -> {
            try {
                ScriptStore.Entry entry = detailEntry(page);
                ui.store.policy(ScriptStore.cookiePermission(entry.id), enabled);
            } catch (RuntimeException failure) {
                NativeUi.snackbar(scroll, string(page.activity, R.string.could_not_save_settings), null, null);
            }
            page.refresh.run();
        };

        page.refresh = () -> {
            ScriptStore.Entry entry = ui.store.find(page.args.getString("scriptId"));
            if (entry == null) {
                page.finish();
                return;
            }
            UserScript script = entry.script;
            permissions.setVisibility(script.values("grant").contains("GM_cookie")
                    || script.values("grant").contains("GM.cookie") ? View.VISIBLE : View.GONE);
            httpOnly.setOnCheckedChangeListener(null);
            httpOnly.setChecked(ui.store.optedIn(ScriptStore.cookiePermission(entry.id)));
            httpOnly.setOnCheckedChangeListener(permissionChange);
            permissionHint.setText(ui.store.optedIn(ScriptStore.COOKIE_HTTP_ONLY)
                    ? string(page.activity, R.string.allow_reading_and_creating_httponly_cookies_on_matching)
                    : ModuleStrings.forHost(page.activity).getString(R.string.httponly_global_required,
                            string(page.activity, R.string.module_settings), string(page.activity, R.string.enable_scripts)));
            name.setText(script.displayName(ModuleStrings.locale(activity)));
            ui.icons.bind(icon, script, entry.sourceUrl);
            links.removeAllViews();
            ui.scriptLinks(links, entry);
            related.setVisibility(links.getChildCount() == 0 ? View.GONE : View.VISIBLE);
            String author = String.join(string(page.activity, R.string.script_list_separator), script.values("author"));
            authorName.setText(author);
            authorName.setVisibility(author.isEmpty() ? View.GONE : View.VISIBLE);
            description.setText(script.displayDescription(ModuleStrings.locale(activity)));
            description.setVisibility(description.length() == 0 ? View.GONE : View.VISIBLE);
            versionRow.setText(ui.version(activity, script));
            size.setText(ScriptDetails.size(script));
            sites.setText(ScriptDetails.sites(script));
            features.setText(ScriptDetails.features(script));
            exclusionCount.setText(string(page.activity, R.string.custom_exclusions_label)
                    + (ui.store.exclusions(entry.id).rules.size() + ui.store.legacyExcludedSites(entry.id).size()));
            exclusionList.removeAllViews();
            ui.exclusionRules(exclusionList, entry.id,
                    rule -> ui.editExclusion(activity, entry.id, rule, exclusionsChanged), exclusionsChanged);
            updated.setText(string(page.activity, R.string.updated_label) + ui.updatedDate(activity, entry.updatedAt));
            updated.setContentDescription(string(page.activity, R.string.local_source_updated) + ui.updatedDate(activity, entry.updatedAt));
            metadata.removeAllViews();
            java.util.List<String> downloads = script.values("downloadURL");
            if (!downloads.isEmpty()) {
                java.util.List<String> shown = new java.util.ArrayList<>(downloads.size());
                for (String item : downloads) {
                    shown.add(item.startsWith("data:") ? string(page.activity, R.string.embedded_image_data_url)
                            : ScriptDetails.displayUrl(item));
                }
                TextView url = detailRow(metadata, string(page.activity, R.string.update_download_url), null);
                url.setText(String.join("\n", shown));
            }
            metadata.setVisibility(metadata.getChildCount() == 0 ? View.GONE : View.VISIBLE);
        };

        ui.updateObservers.add(new WeakReference<>(page));
        page.saveState = () -> page.args.putInt("scrollY", scroll.getScrollY());
        scroll.post(() -> scroll.scrollTo(0, page.args.getInt("scrollY", 0)));
        page.refresh.run();
        scroll.requestFocus();
        this.root = NativeScriptUi.settingsFrame(context, scroll, (left, right) ->
                contents.setPadding(left, NativeUi.dp(context, 8), right, NativeUi.dp(context, 16)));
    }

    private ScriptStore.Entry detailEntry(ChromeSettingsPages.Page page) {
        ScriptStore.Entry entry = ui.store.find(page.args.getString("scriptId"));
        if (entry == null) throw new IllegalStateException(string(page.activity, R.string.script_deleted));
        return entry;
    }

    private TextView detailRow(LinearLayout group, String label, Runnable action) {
        Context context = group.getContext();
        if (group.getChildCount() > 0) {
            View divider = new View(context);
            divider.setBackgroundColor(NativeUi.surface(context));
            group.addView(divider, new LinearLayout.LayoutParams(-1, NativeUi.dp(context, 2)));
        }
        if (action != null) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(NativeUi.dp(context, 56));
            row.setPadding(NativeUi.dp(context, 16), NativeUi.dp(context, 12),
                    NativeUi.dp(context, 16), NativeUi.dp(context, 12));
            TextView title = ui.text(row, label, 16);
            title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            View chevron = AboutPage.chevronView(context, NativeUi.color(context, android.R.attr.textColorSecondary));
            chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(chevron, new LinearLayout.LayoutParams(NativeUi.dp(context, 20), NativeUi.dp(context, 20)));
            NativeUi.selectable(row);
            row.setOnClickListener(view -> ui.attempt(context, action));
            group.addView(row, new LinearLayout.LayoutParams(-1, -2));
            return title;
        }
        LinearLayout row = ui.column(context);
        row.setPadding(NativeUi.dp(context, 16), NativeUi.dp(context, 12),
                NativeUi.dp(context, 16), NativeUi.dp(context, 12));
        ui.text(row, label, 16);
        TextView value = ui.secondary(row, "");
        value.setTextSize(14);
        makeSelectable(value);
        group.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return value;
    }

    private static void makeSelectable(TextView view) {
        view.setTextIsSelectable(true);
    }
}
