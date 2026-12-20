// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;



import io.github.chromix.adblock.AdBlockLists;
import io.github.chromix.adblock.AdBlockPresets;
import io.github.chromix.core.DiagnosticMessages;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** AdBlock preset & custom subscription management screen extracted from NativeScriptUi. */
final class AdBlockSubscriptionPage {
    private final NativeScriptUi ui;
    final ChromeSettingsPages.Page page;
    final LinearLayout list;
    final ScriptRefreshLayout pull;
    final TextView summary;
    final Button updateAll;
    final View root;
    final List<Runnable> cardStates = new ArrayList<>();
    long rendered = -1, configVersion = -1;
    boolean globalEnabled;
    int enabledCount;
    final List<String> enabledUrls = new ArrayList<>();

    AdBlockSubscriptionPage(NativeScriptUi ui, ChromeSettingsPages.Page page) {
        this.ui = ui;
        this.page = page;

        LinearLayout layout = ui.pageLayout(page.activity);
        Context context = layout.getContext();
        NativeUi.focusPageOnAttach(layout);
        layout.setPadding(0, NativeUi.dp(context, 4), 0, 0);

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.VERTICAL);
        layout.addView(header, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout topRow = ui.actions(header);
        topRow.setPadding(NativeUi.dp(context, 4), NativeUi.dp(context, 2), 0, NativeUi.dp(context, 2));
        summary = ui.text(topRow, "", 14);
        summary.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        summary.setMaxLines(1);
        summary.setEllipsize(TextUtils.TruncateAt.END);
        ((LinearLayout.LayoutParams) summary.getLayoutParams()).width = 0;
        ((LinearLayout.LayoutParams) summary.getLayoutParams()).weight = 1;

        ui.iconAction(topRow, Icon.ADD, string(page.activity, R.string.add_subscription), () -> editAdblockSubscription(page, null));
        updateAll = ui.iconAction(topRow, Icon.UPDATE, string(page.activity, R.string.update_all_enabled_subscriptions), () -> updateSubscriptions(null));

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        pull = new ScriptRefreshLayout(scroll, NativeUi.accent(context));
        pull.canRefresh = true;
        pull.onRefresh = () -> {
            if (enabledCount == 0) {
                pull.refreshing(false);
                ui.toast(page.activity, string(page.activity, R.string.enable_at_least_one_subscription_to_update));
                return;
            }
            updateSubscriptions(null);
        };
        layout.addView(pull, new LinearLayout.LayoutParams(-1, 0, 1));

        list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);

        root = NativeScriptUi.settingsFrame(context, layout, (left, right) -> {
            header.setPadding(left, 0, right, 0);
            list.setPadding(left, NativeUi.dp(context, 4), right, NativeUi.dp(context, 16));
        });

        page.refresh = this::refresh;
        // The service ticks every second. Rebind only when attached and subscription state changes.
        Runnable observer = () -> { if (page.active) refresh(); };
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {
                ui.adblock.observeStatus(observer);
                refresh();
            }
            @Override public void onViewDetachedFromWindow(View v) {
                ui.adblock.removeStatusObserver(observer);
            }
        });
        refresh();
    }

    private void refresh() {
        long version = ui.adblock.subscriptionVersion();
        if (rendered == version) return;
        if (configVersion != ui.adblock.configVersion()) {
            JSONObject config = ui.adblockConfig();
            JSONArray sources = config.optJSONArray("subscriptions");
            globalEnabled = config.optBoolean("enabled");
            enabledUrls.clear();
            enabledUrls.addAll(AdBlockLists.enabledSources(config));
            enabledCount = enabledUrls.size();
            list.removeAllViews();
            cardStates.clear();

            List<JSONObject> builtIns = new ArrayList<>();
            List<JSONObject> customSources = new ArrayList<>();
            for (int i = 0; sources != null && i < sources.length(); i++) {
                JSONObject source = sources.optJSONObject(i);
                if (source == null) continue;
                if (source.optBoolean("builtIn")) builtIns.add(source);
                else customSources.add(source);
            }

            LinearLayout presetRows = addGroup("built_in", string(page.activity, R.string.built_in_subscriptions), builtIns);
            addRowDivider(presetRows);
            Context footerContext = presetRows.getContext();
            Button presets = ui.material.textButton(footerContext);
            presets.setText(string(page.activity, R.string.reset_built_in_subscriptions));
            LinearLayout.LayoutParams resetParams = new LinearLayout.LayoutParams(-2, -2);
            resetParams.gravity = Gravity.END;
            resetParams.setMarginEnd(NativeUi.dp(footerContext, 8));
            presetRows.addView(presets, resetParams);
            presets.setOnClickListener(v -> {
                try {
                    JSONObject current = ui.adblockConfig();
                    String expected = current.toString();
                    JSONArray defaults = AdBlockPresets.resetBuiltIns(current.getJSONArray("subscriptions"),
                            AdBlockPresets.systemCountry());
                    ui.confirmDanger(page.activity, string(page.activity, R.string.reset_built_in_subscriptions_label),
                            string(page.activity, R.string.restore_the_subscriptions_for_this_region_and_their),
                            string(page.activity, R.string.reset), string(page.activity, R.string.cancel), () -> {
                                try {
                                    ui.adblock.save("subscriptions", defaults, expected);
                                    ui.toast(page.activity, string(page.activity, R.string.built_in_subscriptions_reset));
                                } catch (Exception failure) {
                                    ui.fileError(page.activity, string(page.activity, R.string.could_not_reset_built_in_subscriptions), failure.getMessage());
                                }
                            });
                } catch (Exception failure) {
                    ui.fileError(page.activity, string(page.activity, R.string.could_not_reset_built_in_subscriptions), failure.getMessage());
                }
            });
            LinearLayout customRows = addGroup("custom", string(page.activity, R.string.custom_subscriptions), customSources);
            if (customSources.isEmpty()) {
                addRowDivider(customRows);
                TextView empty = ui.secondary(customRows, string(page.activity, R.string.tap_to_add_a_custom_filter_list_url));
                Context context = customRows.getContext();
                empty.setPadding(NativeUi.dp(context, 16), NativeUi.dp(context, 14),
                        NativeUi.dp(context, 16), NativeUi.dp(context, 14));
            }
            configVersion = ui.adblock.configVersion();
        }
        rendered = version;
        boolean preparing = ui.adblock.preparing();
        pull.refreshing(preparing);
        updateAll.setEnabled(enabledCount > 0);
        updateAll.setAlpha(enabledCount > 0 && !preparing ? 1f : 0.45f);
        bindSummary(preparing);
        for (Runnable bind : cardStates) bind.run();
    }

    private void updateSubscriptions(String url) {
        if (ui.adblock.updateSubscriptions(url)) return;
        boolean busy = ui.adblock.preparing();
        pull.refreshing(busy);
        ui.toast(page.activity, string(page.activity, busy ? R.string.adblock_update_busy
                : R.string.enable_at_least_one_subscription_to_update));
    }

    private void bindSummary(boolean preparing) {
        long liveRules = ui.adblock.ruleCount();
        long cachedRules = ui.adblock.cachedRuleCount();
        int failedCount = 0;
        for (String url : enabledUrls) if (!ui.adblock.sourceNote(url).isEmpty()) failedCount++;
        if (preparing) {
            summary.setText(ui.adblock.preparingLabel(ModuleStrings.forHost(page.activity)));
        } else if (!globalEnabled) {
            summary.setText(cachedRules > 0
                    ? ModuleStrings.forHost(page.activity).getString(R.string.ad_blocking_off_d_rules_cached, cachedRules)
                    : string(page.activity, R.string.ad_blocking_off));
        } else if (liveRules >= 0) {
            String base = ModuleStrings.forHost(page.activity).getString(R.string.d_active_rules, liveRules);
            summary.setText(failedCount > 0 ? base + " · " + failedCount + string(page.activity, R.string.failed_label) : base);
        } else {
            summary.setText(failedCount > 0 ? failedCount + string(page.activity, R.string.subscription_updates_failed) : string(page.activity, R.string.rules_not_loaded));
        }
    }

    private LinearLayout addGroup(String key, String title, List<JSONObject> sources) {
        int enabled = 0;
        for (JSONObject source : sources) {
            if (source.optBoolean("enabled")) enabled++;
        }
        LinearLayout rows = groupContainer(key, title, ModuleStrings.forHost(page.activity)
                .getString(R.string.subscription_ratio, enabled, sources.size()));
        for (JSONObject source : sources) {
            addSubscriptionRow(rows, source, source.optString("title"), source.optString("url"));
        }
        return rows;
    }

    private LinearLayout groupContainer(String key, String groupTitle, String countText) {
        Context context = list.getContext();
        LinearLayout container = ui.detailGroup(list);
        ((LinearLayout.LayoutParams) container.getLayoutParams()).bottomMargin = NativeUi.dp(context, 12);
        boolean expanded = page.args.getBoolean(key, false);

        LinearLayout header = ui.actions(container);
        header.setPadding(NativeUi.dp(context, 16), NativeUi.dp(context, 8), NativeUi.dp(context, 14), NativeUi.dp(context, 8));
        header.setMinimumHeight(NativeUi.dp(context, 48));
        NativeUi.selectable(header);

        TextView heading = ui.text(header, groupTitle, 14);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setTextColor(NativeUi.accent(context));
        heading.setAccessibilityHeading(true);
        ((LinearLayout.LayoutParams) heading.getLayoutParams()).weight = 1;
        ((LinearLayout.LayoutParams) heading.getLayoutParams()).width = 0;

        TextView count = ui.secondary(header, countText);
        count.setTextSize(12);
        ((LinearLayout.LayoutParams) count.getLayoutParams()).setMarginEnd(NativeUi.dp(context, 6));

        LinearLayout rows = new LinearLayout(context);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setVisibility(expanded ? View.VISIBLE : View.GONE);

        android.widget.ImageView chevron = new android.widget.ImageView(context);
        Runnable bindChevron = () -> {
            ChromeUiIcon icon = new ChromeUiIcon(context, rows.getVisibility() == View.VISIBLE ? Icon.COLLAPSE : Icon.EXPAND);
            icon.setTintList(count.getTextColors());
            chevron.setImageDrawable(icon);
        };
        header.addView(chevron, new LinearLayout.LayoutParams(NativeUi.dp(context, 20), NativeUi.dp(context, 20)));
        container.addView(rows, new LinearLayout.LayoutParams(-1, -2));
        bindChevron.run();

        Runnable syncLabel = () -> header.setContentDescription(groupTitle + "，" + countText
                + (rows.getVisibility() == View.VISIBLE ? string(page.activity, R.string.tap_to_collapse) : string(page.activity, R.string.tap_to_expand)));
        syncLabel.run();
        header.setOnClickListener(v -> {
            boolean next = rows.getVisibility() != View.VISIBLE;
            page.args.putBoolean(key, next);
            ListUi.reveal(rows, next);
            bindChevron.run();
            syncLabel.run();
        });
        return rows;
    }

    private void addRowDivider(LinearLayout parent) {
        Context context = parent.getContext();
        View line = new View(context);
        line.setBackgroundColor(NativeUi.surface(context));
        parent.addView(line, new LinearLayout.LayoutParams(-1, NativeUi.dp(context, 1)));
    }

    private void addSubscriptionRow(LinearLayout groupRows, JSONObject source, String title, String url) {
        addRowDivider(groupRows);
        Context context = groupRows.getContext();
        LinearLayout row = ui.actions(groupRows);
        row.setPadding(NativeUi.dp(context, 4), NativeUi.dp(context, 4), NativeUi.dp(context, 12), NativeUi.dp(context, 4));

        String name = title.isEmpty() ? conciseUrl(url) : title;
        LinearLayout info = new LinearLayout(context);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(NativeUi.dp(context, 12), NativeUi.dp(context, 8), NativeUi.dp(context, 8), NativeUi.dp(context, 8));
        info.setMinimumHeight(NativeUi.dp(context, 48));
        NativeUi.selectable(info);
        info.setOnClickListener(v -> ui.attempt(context, () -> editAdblockSubscription(page, source)));
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1));

        TextView label = ui.text(info, name, 15);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setMaxLines(2); label.setEllipsize(TextUtils.TruncateAt.END);

        TextView meta = ui.secondary(info, "");
        meta.setTextSize(UiMetrics.SUPPORTING);
        meta.setMaxLines(2); meta.setEllipsize(TextUtils.TruncateAt.END);
        meta.setMinLines(2);
        if (!name.equals(conciseUrl(url))) {
            TextView address = ui.secondary(info, conciseUrl(url));
            address.setTextSize(UiMetrics.CAPTION);
            address.setSingleLine(true);
            address.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        }

        LinearLayout action = new LinearLayout(context);
        row.addView(action, new LinearLayout.LayoutParams(-2, -2));
        Button update = ui.iconAction(action, Icon.UPDATE, string(page.activity, R.string.update) + name,
                () -> updateSubscriptions(url));
        android.widget.ProgressBar progress = new android.widget.ProgressBar(context);
        int inset = NativeUi.dp(context, 13);
        progress.setPadding(inset, inset, inset, inset);
        progress.setIndeterminateTintList(NativeUi.enabledColors(NativeUi.accent(context)));
        progress.setVisibility(View.GONE);
        int size = NativeUi.dp(context, UiMetrics.CONTROL_HEIGHT);
        action.addView(progress, new LinearLayout.LayoutParams(size, size));

        boolean subEnabled = source.optBoolean("enabled");
        CompoundButton toggle = ui.material.toggle(context);
        toggle.setChecked(subEnabled);
        toggle.setContentDescription(string(page.activity, R.string.enable_subscription) + name);
        row.addView(toggle);
        toggle.setOnCheckedChangeListener((button, value) -> {
            try {
                saveSubscription(source, new JSONObject(source.toString()).put("enabled", value));
            } catch (Exception error) {
                button.setOnCheckedChangeListener(null);
                configVersion = rendered = -1;
                refresh();
                ui.fileError(page.activity, string(page.activity, R.string.could_not_save), error.getMessage());
            }
        });

        int defaultMetaColor = meta.getCurrentTextColor();
        cardStates.add(() -> {
            boolean updating = ui.adblock.updating(url);
            progress.setVisibility(updating ? View.VISIBLE : View.GONE);
            update.setVisibility(updating ? View.GONE : View.VISIBLE);
            bindRowMeta(meta, defaultMetaColor, update, url, subEnabled, updating);
        });
    }

    private void bindRowMeta(TextView meta, int defaultColor, Button update, String url, boolean subEnabled, boolean isUpdating) {
        Context context = meta.getContext();
        boolean preparing = ui.adblock.preparing();
        long updatedAt = ui.adblock.updatedAt(url);
        int ruleCount = ui.adblock.sourceRuleCount(url);
        String note = ui.adblock.sourceNote(url);
        if (isUpdating) {
            meta.setTextColor(NativeUi.accent(context));
            meta.setText(string(page.activity, R.string.downloading_update));
        } else if (!note.isEmpty()) {
            meta.setTextColor(NativeUi.error(context));
            meta.setText(string(page.activity, R.string.update_failed)
                    + DiagnosticMessages.display(ModuleStrings.forHost(page.activity), note));
        } else if (subEnabled && ruleCount >= 0 && updatedAt > 0) {
            meta.setTextColor(defaultColor);
            meta.setText(ModuleStrings.forHost(page.activity).getString(R.string.d_rules_updated_s, ruleCount, ui.updatedDate(page.activity, updatedAt)));
        } else if (updatedAt > 0) {
            meta.setTextColor(defaultColor);
            meta.setText((subEnabled ? string(page.activity, R.string.cached) : string(page.activity, R.string.downloaded_disabled)) + string(page.activity, R.string.updated) + ui.updatedDate(page.activity, updatedAt));
        } else {
            meta.setTextColor(defaultColor);
            meta.setText(subEnabled ? string(page.activity, R.string.not_downloaded_tap_the_update_button_to_download) : string(page.activity, R.string.not_downloaded));
        }
        update.setEnabled(!isUpdating);
        update.setAlpha(preparing ? 0.35f : 1f);
    }

    private static String conciseUrl(String raw) {
        Uri parsed = Uri.parse(raw);
        String host = parsed.getHost(), path = parsed.getPath();
        if (host == null || host.isEmpty()) return raw;
        if (path == null || path.isEmpty() || "/".equals(path)) return host;
        return host + path;
    }

    private void saveSubscription(JSONObject previous, JSONObject replacement) throws Exception {
        ui.adblock.saveCustomSubscription(previous, replacement);
    }

    private void editAdblockSubscription(ChromeSettingsPages.Page page, JSONObject previous) {
        Activity activity = page.activity;
        boolean editing = previous != null;
        String heading = editing ? string(page.activity, R.string.edit_subscription) : string(page.activity, R.string.add_subscription);
        Dialog dialog = ui.dialog(activity, heading, false);
        dialog.setCanceledOnTouchOutside(false);
        Context ctx = dialog.getContext();

        LinearLayout layout = NativeUi.dialogContainer(ctx);
        layout.addView(NativeUi.dialogTitle(ctx, heading, false), new LinearLayout.LayoutParams(-1, -2));

        TextView subtitle = NativeUi.dialogBody(ctx,
                editing ? string(page.activity, R.string.change_the_url_name_or_trust_setting)
                        : string(page.activity, R.string.add_a_filter_list_url), false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = NativeUi.dp(ctx, 4);
        layout.addView(subtitle, subLp);

        ScrollView formScroll = NativeUi.boundedScroll(ctx, .55f);
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        formScroll.addView(form, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, -2);
        scrollLp.topMargin = NativeUi.dp(ctx, 16);
        layout.addView(formScroll, scrollLp);

        // 1. Primary required field: Subscription URL + one-tap Paste
        final NativeUi.OutlinedField[] urlFieldRef = new NativeUi.OutlinedField[1];
        NativeUi.OutlinedField urlField = ui.material.outlinedField(
                ctx,
                string(page.activity, R.string.subscription_url_required),
                "https://raw.githubusercontent.com/easylist/easylist/gh-pages/easylist.txt",
                string(page.activity, R.string.use_a_direct_https_or_http_filter_list),
                true,
                string(page.activity, R.string.paste),
                () -> NativeUi.pasteToField(activity, urlFieldRef[0], false));
        urlFieldRef[0] = urlField;
        EditText url = urlField.input;
        url.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        url.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        if (editing) url.setText(previous.optString("url"));
        form.addView(urlField.root, new LinearLayout.LayoutParams(-1, -2));

        // 2. Optional field: Display Name
        NativeUi.OutlinedField titleField = ui.material.outlinedField(
                ctx,
                string(page.activity, R.string.subscription_name_optional),
                string(page.activity, R.string.example_my_filters),
                string(page.activity, R.string.defaults_to_the_filename_without_its_extension_or),
                true,
                null,
                null);
        EditText title = titleField.input;
        title.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        title.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        if (editing) title.setText(previous.optString("title"));
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(-1, -2);
        titleLp.topMargin = NativeUi.dp(ctx, 14);
        form.addView(titleField.root, titleLp);

        // 3. M3 Expressive switch container row
        LinearLayout switchRow = new LinearLayout(ctx);
        switchRow.setOrientation(LinearLayout.HORIZONTAL);
        switchRow.setGravity(Gravity.CENTER_VERTICAL);
        switchRow.setMinimumHeight(NativeUi.dp(ctx, 60));
        switchRow.setPaddingRelative(NativeUi.dp(ctx, 16), NativeUi.dp(ctx, 10),
                NativeUi.dp(ctx, 12), NativeUi.dp(ctx, 10));
        switchRow.setBackground(NativeUi.shape(ctx, NativeUi.surface(ctx), 16));
        switchRow.setClipToOutline(true);
        NativeUi.selectable(switchRow, 16);

        LinearLayout switchCopy = new LinearLayout(ctx);
        switchCopy.setOrientation(LinearLayout.VERTICAL);
        TextView swTitle = ui.text(switchCopy, string(page.activity, R.string.trust_subscription), 15);
        swTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        swTitle.setPadding(0, 0, 0, 0);
        TextView swSub = ui.secondary(switchCopy, string(page.activity, R.string.this_list_and_future_updates_can_run_privileged));
        swSub.setTextSize(12);
        swSub.setPadding(0, NativeUi.dp(ctx, 2), 0, 0);
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(0, -2, 1);
        copyLp.setMarginEnd(NativeUi.dp(ctx, 12));
        switchRow.addView(switchCopy, copyLp);

        CompoundButton trusted = ui.material.toggle(ctx);
        trusted.setContentDescription(string(page.activity, R.string.trust_subscription));
        Runnable updateTrustAvailability = () -> {
            boolean https = url.getText().toString().trim().regionMatches(true, 0, "https://", 0, 8);
            trusted.setEnabled(https);
            switchRow.setEnabled(https);
        };
        switchRow.addView(trusted, new LinearLayout.LayoutParams(-2, -2));
        switchRow.setOnClickListener(v -> trusted.toggle());
        updateTrustAvailability.run();
        trusted.setChecked(trusted.isEnabled() && editing && previous.optBoolean("trusted"));
        url.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                trusted.setChecked(false);
                updateTrustAvailability.run();
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });

        LinearLayout.LayoutParams enLp = new LinearLayout.LayoutParams(-1, -2);
        enLp.topMargin = NativeUi.dp(ctx, 16);
        form.addView(switchRow, enLp);

        Runnable submit = () -> {
            try {
                String rawUrl = url.getText().toString().trim();
                if (rawUrl.isEmpty()) {
                    throw new IllegalArgumentException(string(page.activity, R.string.enter_a_subscription_url));
                }
                String cleanUrl = io.github.chromix.core.RemoteUrls.httpUrl(rawUrl);
                JSONObject source = new JSONObject().put("url", cleanUrl)
                        .put("builtIn", editing && previous.optBoolean("builtIn") && cleanUrl.equals(previous.getString("url")))
                        .put("title", title.getText().toString().trim())
                        .put("enabled", !editing || previous.getBoolean("enabled"));
                if (trusted.isChecked()) {
                    source.put("trusted", true);
                }
                saveSubscription(previous, source);
                ui.hideKeyboard(url);
                dialog.dismiss();
                page.refresh.run();
                NativeUi.snackbar(root, editing ? string(page.activity, R.string.subscription_updated) : string(page.activity, R.string.subscription_added), null, null);
            } catch (Exception failure) {
                urlField.setError(failure.getMessage());
                url.requestFocus();
            }
        };

        url.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT) {
                title.requestFocus();
                return true;
            }
            return false;
        });
        title.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                submit.run();
                return true;
            }
            return false;
        });

        // 4. Unified M3 Action Bar
        LinearLayout buttons = ui.actions(layout);
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        ((LinearLayout.LayoutParams) buttons.getLayoutParams()).topMargin = NativeUi.dp(ctx, 20);
        if (editing) {
            String display = previous.optString("title").isEmpty() ? previous.optString("url") : previous.optString("title");
            Button delete = ui.material.compactDangerButton(ctx);
            delete.setText(string(page.activity, R.string.delete));
            delete.setSingleLine(true);
            delete.setMaxLines(1);
            delete.setOnClickListener(v -> ui.confirmDanger(activity, string(page.activity, R.string.delete_subscription), display, string(page.activity, R.string.delete), string(page.activity, R.string.cancel), () -> {
                try {
                    saveSubscription(previous, null);
                    ui.hideKeyboard(url);
                    dialog.dismiss();
                    page.refresh.run();
                    NativeUi.snackbar(root, string(page.activity, R.string.subscription_deleted), null, null);
                } catch (Exception error) {
                    ui.fileError(activity, string(page.activity, R.string.could_not_delete), error.getMessage());
                }
            }));
            buttons.addView(delete, new LinearLayout.LayoutParams(-2, -2));
            buttons.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1));

            Button cancel = ui.material.compactNeutralButton(ctx);
            cancel.setText(string(page.activity, R.string.cancel));
            cancel.setSingleLine(true);
            cancel.setMaxLines(1);
            cancel.setOnClickListener(v -> { ui.hideKeyboard(url); dialog.dismiss(); });
            buttons.addView(cancel, new LinearLayout.LayoutParams(-2, -2));

            Button save = ui.material.compactPrimaryButton(ctx);
            save.setText(string(page.activity, R.string.save));
            save.setSingleLine(true);
            save.setMaxLines(1);
            save.setOnClickListener(v -> submit.run());
            LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(-2, -2);
            saveLp.setMarginStart(NativeUi.dp(ctx, 8));
            buttons.addView(save, saveLp);
        } else {
            Button cancel = ui.material.tonalButton(ctx);
            cancel.setText(string(page.activity, R.string.cancel));
            cancel.setSingleLine(true);
            cancel.setMaxLines(1);
            cancel.setOnClickListener(v -> { ui.hideKeyboard(url); dialog.dismiss(); });
            buttons.addView(cancel, new LinearLayout.LayoutParams(-2, -2));

            Button save = ui.material.button(ctx, true);
            save.setText(string(page.activity, R.string.add));
            save.setSingleLine(true);
            save.setMaxLines(1);
            save.setOnClickListener(v -> submit.run());
            LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(-2, -2);
            saveLp.setMarginStart(NativeUi.dp(ctx, 8));
            buttons.addView(save, saveLp);
        }

        NativeUi.presentDialog(activity, dialog, layout, NativeUi.DIALOG_WIDE);
    }
}
