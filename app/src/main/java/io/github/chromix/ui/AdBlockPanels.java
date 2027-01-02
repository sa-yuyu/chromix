// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.core.RemoteUrls;
import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;






import io.github.chromix.adblock.AdBlockCosmetics;
import io.github.chromix.adblock.AdBlockPickerPresentation;
import io.github.chromix.adblock.AdBlockSession;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.HostReflection;
import io.github.chromix.core.ModuleLog;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/** Dedicated AdBlock bottom sheet and floating element picker extracted from NativeScriptUi. */
final class AdBlockPanels {
    private AdBlockPanels() { }

    static void siteSwitch(NativeScriptUi ui, LinearLayout parent, String site,
                           java.util.function.Consumer<Boolean> changed) {
        siteSwitch(ui, parent, site, false, changed);
    }

    static void siteSwitch(NativeScriptUi ui, LinearLayout parent, String site, boolean compact,
                           java.util.function.Consumer<Boolean> changed) {
        Context context = parent.getContext();
        try {
            String desc = string(context, R.string.enable_ad_blocking_on_this_site);
            boolean checked = ui.adblock.storedSiteEnabled(site);
            var toggle = compact ? ui.compactPanelSwitch(parent, desc, checked)
                    : ui.panelSwitch(parent, desc, checked);
            toggle.setOnCheckedChangeListener((view, enabled) -> {
                try {
                    ui.adblock.siteEnabled(site, enabled);
                } catch (Exception error) {
                    boolean stored = !enabled;
                    try { stored = ui.adblock.storedSiteEnabled(site); } catch (Exception ignored) { }
                    view.setChecked(stored);
                    ui.toast(context, io.github.chromix.core.DiagnosticMessages.display(
                            ModuleStrings.forHost(context), error.getMessage()));
                    return;
                }
                ui.attempt(context, () -> changed.accept(enabled));
            });
        } catch (Exception error) { ui.toast(context, error.getMessage()); }
    }

    static void showPanel(NativeScriptUi ui, Activity activity) {
        Object tab = ui.activeTab(activity);
        if (tab == null) { ui.pages.open(activity, "adblock"); return; }
        Dialog dialog = ui.dialog(activity, string(activity, R.string.ad_blocking_on_this_page), true, ChromeHost.incognito(tab));
        Context ctx = dialog.getContext();
        ScriptPanelLayout sheet = new ScriptPanelLayout(ctx);
        NativeScriptUi.PanelHost host = new NativeScriptUi.PanelHost() {
            @Override public boolean isShowing() { return dialog.isShowing(); }
            @Override public void dismiss() { if (dialog.isShowing()) dialog.dismiss(); }
            @Override public void notifyChanged(String message, Runnable reloadAction) {
                NativeUi.snackbar(sheet, message, string(activity, R.string.reload_now), reloadAction);
            }
        };
        NativeScriptUi.PanelSession session = buildPanelContent(ui, activity, ctx, sheet.content, host);
        dialog.setOnDismissListener(ignored -> session.cleanup().run());
        if (!sheet.show(activity, dialog)) { session.cleanup().run(); return; }
        session.start().run();
    }

    static NativeScriptUi.PanelSession buildPanelContent(NativeScriptUi ui, Activity activity, Context ctx,
                                                         LinearLayout container, NativeScriptUi.PanelHost host) {
        Object tab = ui.activeTab(activity);
        if (tab == null) {
            TextView empty = ui.secondary(container, string(activity, R.string.no_open_tab));
            empty.setPadding(0, NativeUi.dp(ctx, 8), 0, NativeUi.dp(ctx, 12));
            Button settingsBtn = ui.material.compactOutlinedButton(ctx);
            settingsBtn.setText(string(activity, R.string.ad_blocking_settings));
            settingsBtn.setOnClickListener(v -> { host.dismiss(); ui.pages.open(activity, "adblock"); });
            container.addView(settingsBtn, new LinearLayout.LayoutParams(-2, -2));
            return new NativeScriptUi.PanelSession(() -> { }, () -> { });
        }
        Object contents = HostReflection.callMethod(tab, "getWebContents");
        String url = ChromeHost.urlSpec(HostReflection.callMethod(tab, "getUrl"));
        String site = RemoteUrls.site(url);
        boolean privateTab = (Boolean) HostReflection.callMethod(tab, "isIncognito");
        boolean incognitoBlocked = privateTab && !ui.adblock.incognitoEnabled();
        boolean supported = !incognitoBlocked && !site.isEmpty();
        String settingsRoute = incognitoBlocked ? "incognito_settings" : "adblock";
        String settingsLabel = incognitoBlocked ? string(activity, R.string.incognito_settings) : string(activity, R.string.ad_blocking_settings);

        if (!host.embedded()) {
            LinearLayout header = ui.actions(container);
            TextView title = ui.text(header, string(activity, R.string.adblock), 18);
            title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            ui.iconAction(header, Icon.SETTINGS, settingsLabel, () -> { host.dismiss(); ui.pages.open(activity, settingsRoute); });
        }

        LinearLayout identity;
        TextView status;
        Button logBtn = null;
        TextView pageCount = null;
        TextView totalCount = null;
        if (supported) {
            LinearLayout statusCard = new LinearLayout(ctx);
            statusCard.setOrientation(LinearLayout.HORIZONTAL);
            statusCard.setGravity(Gravity.CENTER_VERTICAL);
            if (host.inMenu()) {
                statusCard.setPaddingRelative(NativeUi.dp(ctx, 6), NativeUi.dp(ctx, 2),
                        NativeUi.dp(ctx, 2), NativeUi.dp(ctx, 6));
            } else {
                statusCard.setBackground(NativeUi.shape(ctx, NativeUi.surface(ctx), 20));
                statusCard.setClipToOutline(true);
                statusCard.setPaddingRelative(NativeUi.dp(ctx, 16), NativeUi.dp(ctx, 14),
                        NativeUi.dp(ctx, host.embedded() ? 4 : 12), NativeUi.dp(ctx, 14));
            }
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
            cardLp.topMargin = NativeUi.dp(ctx, host.embedded() ? 0 : 6);
            container.addView(statusCard, cardLp);

            identity = new LinearLayout(ctx);
            identity.setOrientation(LinearLayout.VERTICAL);
            identity.setPaddingRelative(0, NativeUi.dp(ctx, 2), NativeUi.dp(ctx, 12), NativeUi.dp(ctx, 2));
            statusCard.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
            TextView hostText = ui.text(identity, site, 16);
            hostText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            hostText.setSingleLine(true); hostText.setEllipsize(TextUtils.TruncateAt.END);
            hostText.setIncludeFontPadding(false); hostText.setPadding(0, 0, 0, 0);
            hostText.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
            status = ui.secondary(identity, "");
            status.setTextSize(13);
            status.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
            status.setIncludeFontPadding(false);
            status.setPadding(0, NativeUi.dp(ctx, 4), 0, 0);

            siteSwitch(ui, statusCard, site, host.inMenu(), value -> host.notifyChanged(
                    (value ? string(activity, R.string.resumed) : string(activity, R.string.paused))
                            + string(activity, R.string.ad_blocking_on_this_site),
                    () -> ui.reloadTab(activity, tab, contents, host::dismiss)));
            if (host.inMenu()) {
                LinearLayout stats = ui.actions(container);
                ((LinearLayout.LayoutParams) stats.getLayoutParams()).topMargin = NativeUi.dp(ctx, 4);
                pageCount = counter(ui, stats, R.string.menu_page_count);
                if (!privateTab) totalCount = counter(ui, stats, R.string.total_blocked);
            } else if (host.embedded()) {
                ui.iconAction(statusCard, Icon.SETTINGS, string(activity, R.string.ad_blocking_settings), () -> { host.dismiss(); ui.pages.open(activity, "adblock"); });
            }

            LinearLayout quickActions = ui.actions(container);
            ((LinearLayout.LayoutParams) quickActions.getLayoutParams()).topMargin = NativeUi.dp(ctx, host.embedded() ? 8 : 12);

            Button pickBtn = host.inMenu() ? ui.material.button(ctx, true) : ui.material.tonalButton(ctx);
            pickBtn.setText(string(activity, R.string.pick_an_element));
            pickBtn.setTextSize(13);
            pickBtn.setOnClickListener(v -> ui.attempt(activity, () -> {
                AdBlockSession session = ui.adblock.session(contents);
                if (session == null || !session.ready) {
                    host.notifyChanged(string(activity, R.string.enable_ad_blocking_and_wait_for_the_page), null);
                    return;
                }
                host.dismiss(); showPicker(ui, activity, tab, url, session);
            }));
            LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(0, -2, 1);
            if (host.inMenu()) {
                quickActions.addView(pickBtn, pickLp);
                quickActions = ui.actions(container);
                ((LinearLayout.LayoutParams) quickActions.getLayoutParams()).topMargin = NativeUi.dp(ctx, 6);
            } else {
                pickLp.setMarginEnd(NativeUi.dp(ctx, 8));
                quickActions.addView(pickBtn, pickLp);
            }

            logBtn = ui.material.outlinedButton(ctx);
            logBtn.setText(string(activity, R.string.requests));
            logBtn.setTextSize(13);
            logBtn.setOnClickListener(v -> ui.attempt(activity, () -> {
                Bundle args = ChromeSettingsPages.args("adblock_requests");
                args.putInt("tab", ChromeHost.tabId(tab));
                args.putString("url", url);
                host.dismiss(); ui.pages.open(activity, args);
            }));
            quickActions.addView(logBtn, new LinearLayout.LayoutParams(0, -2, 1));
            if (host.inMenu()) {
                Button settings = ui.material.outlinedButton(ctx);
                settings.setText(string(activity, R.string.menu_filter_settings));
                settings.setTextSize(13);
                settings.setOnClickListener(v -> { host.dismiss(); ui.pages.open(activity, settingsRoute); });
                LinearLayout.LayoutParams settingsLp = new LinearLayout.LayoutParams(0, -2, 1);
                settingsLp.setMarginStart(NativeUi.dp(ctx, 6));
                quickActions.addView(settings, settingsLp);
            }
        } else {
            identity = null;
            if (host.embedded()) {
                LinearLayout row = ui.actions(container);
                status = ui.secondary(row, incognitoBlocked ? string(activity, R.string.filtering_is_off_in_incognito_tabs) : string(activity, R.string.filtering_unavailable_on_this_page));
                status.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                ui.iconAction(row, Icon.SETTINGS, settingsLabel, () -> { host.dismiss(); ui.pages.open(activity, settingsRoute); });
            } else {
                status = ui.secondary(container, incognitoBlocked ? string(activity, R.string.filtering_is_off_in_incognito_tabs) : string(activity, R.string.filtering_unavailable_on_this_page));
            }
        }

        final Button finalLogBtn = logBtn;
        final TextView currentPage = pageCount, total = totalCount;
        Runnable update = () -> {
            if (!host.isShowing()) return;
            if (!ui.current(activity, tab, url)) { host.dismiss(); return; }
            if (identity != null) {
                String state = ui.adblock.tabStatus(contents, site, ModuleStrings.forHost(activity));
                String count = ui.adblock.tabBlocked(contents, url);
                if (!TextUtils.equals(status.getText(), state)) {
                    status.setText(state);
                    identity.setContentDescription(site + "，" + state + string(activity, R.string.blocked_on_this_page_label_text) + count);
                }
                if (currentPage != null) {
                    if (!TextUtils.equals(currentPage.getText(), count)) currentPage.setText(count);
                    boolean globalOn = ui.adblock.enabled();
                    boolean siteOn = true;
                    try { siteOn = ui.adblock.storedSiteEnabled(site); }
                    catch (Exception ignored) { }
                    if (!globalOn || !siteOn) {
                        host.badge("—", ModuleStrings.string(ctx, !globalOn ? R.string.off : R.string.menu_bento_paused));
                    } else {
                        String badgeCount = count;
                        try {
                            badgeCount = BottomMenuContent.formatCompactCount(
                                    Long.parseLong(count), ModuleStrings.locale(ctx));
                        } catch (NumberFormatException ignored) { }
                        host.badge(badgeCount, ModuleStrings.string(ctx, R.string.menu_bento_blocked_sub));
                    }
                    if (total != null) {
                        long n = ui.adblock.totalBlocked();
                        String value = n < 0 ? "—" : Long.toString(n);
                        if (!TextUtils.equals(total.getText(), value)) total.setText(value);
                    }
                } else if (finalLogBtn != null) {
                    String btnLabel = string(activity, R.string.blocked_requests) + count + ")";
                    if (!TextUtils.equals(finalLogBtn.getText(), btnLabel)) finalLogBtn.setText(btnLabel);
                }
            }
        };
        Runnable observer = () -> ui.main.post(update);
        Runnable heartbeat = new Runnable() {
            @Override public void run() {
                if (!host.isShowing()) return;
                update.run();
                if (host.isShowing()) ui.main.postDelayed(this, 2500);
            }
        };
        ui.adblock.observeStatus(observer);
        return new NativeScriptUi.PanelSession(heartbeat, () -> {
            ui.adblock.removeStatusObserver(observer);
            ui.main.removeCallbacks(heartbeat);
        });
    }

    private static TextView counter(NativeScriptUi ui, LinearLayout stats, int label) {
        Context ctx = stats.getContext();
        int innerCardFill = NativeUi.dark(ctx) ? NativeUi.surface(ctx) : NativeUi.panelSurface(ctx);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(NativeUi.shape(ctx, innerCardFill, 14));
        box.setPadding(NativeUi.dp(ctx, 10), NativeUi.dp(ctx, 10),
                NativeUi.dp(ctx, 10), NativeUi.dp(ctx, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        if (stats.getChildCount() > 0) lp.setMarginStart(NativeUi.dp(ctx, 6));
        stats.addView(box, lp);
        TextView value = ui.text(box, "—", 20);
        value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        value.setFontFeatureSettings("tnum");
        value.setIncludeFontPadding(false);
        value.setTextColor(NativeUi.accent(ctx));
        value.setGravity(Gravity.CENTER);
        TextView caption = ui.secondary(box, string(ctx, label));
        caption.setTextSize(11.5f);
        caption.setIncludeFontPadding(false);
        caption.setPadding(0, NativeUi.dp(ctx, 3), 0, 0);
        caption.setGravity(Gravity.CENTER);
        return value;
    }

    private static void closePicker(Activity activity, Dialog dialog) {
        if (!activity.isDestroyed() && dialog.isShowing()) {
            try { dialog.dismiss(); } catch (IllegalArgumentException detached) { /* Window already removed. */ }
        }
    }

    static void showPicker(NativeScriptUi ui, Activity activity, Object tab, String url, AdBlockSession session) {
        boolean incognito = tab != null && ChromeHost.incognito(tab);
        Dialog dialog = ui.dialog(activity, string(activity, R.string.pick_an_element), true, incognito);
        Context context = dialog.getContext();
        AdBlockPickerWindow floating = new AdBlockPickerWindow(activity, dialog);
        AdBlockPickerPresentation presentation = new AdBlockPickerPresentation();
        LinearLayout layout = floating.content;
        LinearLayout handle = new LinearLayout(context); handle.setOrientation(LinearLayout.VERTICAL);
        handle.setGravity(Gravity.CENTER_VERTICAL); handle.setPaddingRelative(NativeUi.dp(context, 8), 0, 0, 0);
        handle.setMinimumHeight(NativeUi.dp(context, UiMetrics.CONTROL_HEIGHT));
        floating.header.addView(handle, new LinearLayout.LayoutParams(0, -2, 1));
        View grip = new View(context);
        grip.setBackground(NativeUi.shape(context, NativeUi.surfaceHighest(context), UiMetrics.HANDLE_RADIUS));
        LinearLayout.LayoutParams gripParams = new LinearLayout.LayoutParams(
                NativeUi.dp(context, 28), NativeUi.dp(context, UiMetrics.HANDLE_HEIGHT));
        gripParams.bottomMargin = NativeUi.dp(context, 6); handle.addView(grip, gripParams);
        TextView caption = ui.text(handle, string(activity, R.string.pick_an_element), 13); caption.setPadding(0, 0, 0, 0);
        caption.setMaxLines(1); caption.setEllipsize(TextUtils.TruncateAt.END);
        handle.setContentDescription(string(activity, R.string.drag_to_move_tap_to_expand_or_collapse));
        handle.setFocusable(true); NativeUi.selectable(handle, 16);
        TextView status = ui.secondary(layout, string(activity, R.string.tap_an_element_on_the_page_to_hide));
        status.setMaxLines(3); status.setEllipsize(TextUtils.TruncateAt.END);
        EditText selector = ui.material.inputNoAutofill(context); selector.setHint(string(activity, R.string.css_selector));
        selector.setMaxLines(2); selector.setTextSize(14);
        selector.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams selectorParams = new LinearLayout.LayoutParams(-1, -2);
        selectorParams.topMargin = NativeUi.dp(context, 8); layout.addView(selector, selectorParams);
        class PickerControls {
            boolean busy, selected, updating, edited, previewing;
            boolean canSelectParent, canGoBack;
            String lastSelector = "";
            long notifications;
            Button reselect, parent, back, preview, save, unfold, undo, quickSave;

            void presentation(boolean newSelection) {
                if (!presentation.expanded) ui.hideKeyboard(selector);
                undo.setVisibility(previewing && !presentation.expanded ? View.VISIBLE : View.GONE);
                quickSave.setVisibility(selected && !presentation.expanded ? View.VISIBLE : View.GONE);
                NativeUi.centeredIcon(unfold, presentation.expanded ? Icon.COLLAPSE : Icon.EXPAND);
                String label = presentation.expanded ? string(activity, R.string.collapse_picker) : string(activity, R.string.expand_picker);
                unfold.setContentDescription(label); unfold.setTooltipText(label);
                floating.present(presentation.expanded, presentation.dockTop, newSelection);
            }
            void fold() { presentation.expanded = !presentation.expanded; presentation(false); }

            void enabled() {
                reselect.setEnabled(!busy);
                parent.setEnabled(!busy && selected && canSelectParent);
                back.setEnabled(!busy && selected && canGoBack);
                preview.setEnabled(!busy && selected);
                preview.setText(previewing ? string(activity, R.string.cancel_preview) : string(activity, R.string.preview));
                save.setEnabled(!busy && selected);
                selector.setEnabled(!busy && selected);
                undo.setEnabled(!busy && previewing); quickSave.setEnabled(!busy && selected);
                presentation(false);
            }
            void render(JSONObject state) {
                if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing() || state == null || !state.has("state")) return;
                String name = state.optString("state");
                if ("cancelled".equals(name)) { closePicker(activity, dialog); return; }
                if ("saved".equals(name)) {
                    ui.toast(activity, string(activity, R.string.saved_to_custom_rules_loading_rules)); closePicker(activity, dialog); return;
                }
                selected = "selected".equals(name) || "preview".equals(name) || "saving".equals(name);
                previewing = "preview".equals(name) || "saving".equals(name);
                canSelectParent = state.optBoolean("canSelectParent");
                canGoBack = state.optBoolean("canGoBack");
                boolean newSelection = presentation.accept(name, state.optLong("selectionId", 0),
                        state.optDouble("anchorY", Double.NaN), state.has("error"));
                if (!state.has("error") && state.has("selector")) {
                    String value = state.optString("selector");
                    if (newSelection || !edited || !value.equals(lastSelector)) {
                        updating = true;
                        if (!value.equals(selector.getText().toString())) selector.setText(value);
                        updating = false; edited = false; selector.setError(null);
                    }
                    lastSelector = value;
                }
                String statusText = state.has("error") ? pickerMessage(activity, state.optString("error")) : switch (name) {
                    case "selected" -> "";
                    case "preview" -> string(activity, R.string.preview_matches) + state.optInt("count") + string(activity, R.string.elements);
                    case "saving" -> string(activity, R.string.saving_rule);
                    default -> string(activity, R.string.tap_an_element_on_the_page_to_hide);
                };
                status.setText(statusText);
                status.setVisibility(statusText.isEmpty() ? View.GONE : View.VISIBLE);
                caption.setText(state.has("error") ? string(activity, R.string.action_failed) : switch (name) {
                    case "selected" -> string(activity, R.string.selected_label);
                    case "preview" -> string(activity, R.string.preview_label) + state.optInt("count") + string(activity, R.string.items);
                    case "saving" -> string(activity, R.string.saving);
                    default -> string(activity, R.string.pick_an_element);
                });
                presentation(newSelection); enabled();
            }
            void action(String operation) {
                if (busy || !dialog.isShowing()) return;
                if (activity.isFinishing() || activity.isDestroyed() || !ui.current(activity, tab, url)) { closePicker(activity, dialog); return; }
                boolean usesSelector = "preview".equals(operation) || "save".equals(operation);
                if (usesSelector && edited && selector.getText().toString().trim().isEmpty()) {
                    selector.setError(string(activity, R.string.enter_a_selector)); status.setText(string(activity, R.string.enter_a_css_selector_or_tap_reselect));
                    presentation.expanded = true; presentation(false); return;
                }
                String displayed = selector.getText().toString().trim();
                String value = "save".equals(operation) && !displayed.isEmpty() ? displayed
                        : (usesSelector && edited ? selector.getText().toString() : null);
                long observed = notifications;
                ui.hideKeyboard(selector); busy = true;
                if ("start".equals(operation) || "reselect".equals(operation) || "preview".equals(operation)
                        || "save".equals(operation)) presentation.expanded = false;
                enabled();
                session.picker(operation, value, state -> ui.main.post(() -> {
                    notifications++; render(state);
                })).whenComplete((result, error) -> ui.main.post(() -> {
                    busy = false;
                    if (!dialog.isShowing()) return;
                    if (error != null) {
                        Throwable reason = error;
                        while (reason.getCause() != null) reason = reason.getCause();
                        String message = pickerMessage(activity, error);
                        status.setText(message); caption.setText(string(activity, R.string.action_failed)); presentation.expanded = true;
                        ui.log.failure(ModuleLog.Source.ADBLOCK, "element_picker_" + operation,
                                string(activity, R.string.could_not_pick_element), message, reason);
                    } else if (observed == notifications) {
                        render(result);
                    }
                    enabled();
                }));
            }
        }
        PickerControls controls = new PickerControls();
        controls.undo = ui.iconAction(floating.header, Icon.UNDO, string(activity, R.string.cancel_preview), () -> controls.action("unpreview"));
        controls.quickSave = ui.iconAction(floating.header, Icon.SAVE, string(activity, R.string.save_rule), () -> controls.action("save"));
        controls.unfold = ui.iconAction(floating.header, Icon.EXPAND, string(activity, R.string.expand_picker), controls::fold);
        ui.iconAction(floating.header, Icon.CLOSE, string(activity, R.string.cancel_selection), dialog::dismiss);
        floating.draggable(handle, controls::fold, () -> ui.hideKeyboard(selector));
        selector.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!controls.updating) { controls.edited = true; selector.setError(null); }
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        LinearLayout adjust = ui.actions(layout);
        ((LinearLayout.LayoutParams) adjust.getLayoutParams()).topMargin = NativeUi.dp(context, 12);
        controls.reselect = ui.button(adjust, string(activity, R.string.reselect), () -> controls.action("reselect"));
        controls.parent = ui.button(adjust, string(activity, R.string.parent), () -> controls.action("parent"));
        controls.back = ui.button(adjust, string(activity, R.string.back), () -> controls.action("back"));
        controls.back.setContentDescription(string(activity, R.string.back_to_previous_element));
        for (Button button : new Button[]{controls.reselect, controls.parent, controls.back}) {
            button.setPaddingRelative(NativeUi.dp(context, 8), 0, NativeUi.dp(context, 8), 0);
        }
        LinearLayout finish = ui.actions(layout);
        ((LinearLayout.LayoutParams) finish.getLayoutParams()).topMargin = NativeUi.dp(context, 12);
        controls.preview = ui.button(finish, string(activity, R.string.preview), () -> controls.action(controls.previewing ? "unpreview" : "preview"));
        controls.save = ui.button(finish, string(activity, R.string.save_rule), true, () -> controls.action("save"));
        controls.enabled();
        Runnable watch = new Runnable() {
            @Override public void run() {
                if (!dialog.isShowing()) return;
                if (activity.isFinishing() || activity.isDestroyed() || !ui.current(activity, tab, url) || session.closed) { closePicker(activity, dialog); return; }
                ui.main.postDelayed(this, 500);
            }
        };
        dialog.setOnDismissListener(ignored -> {
            ui.main.removeCallbacks(watch); floating.dispose(); session.cancelPicker();
        });
        if (!floating.show()) { floating.dispose(); session.cancelPicker(); return; }
        controls.action("start"); watch.run();
    }

    static String pickerMessage(Activity activity, Throwable error) {
        return string(activity, pickerMessageRes(error));
    }

    static String pickerMessage(Activity activity, String message) {
        return string(activity, pickerMessageRes(message));
    }

    static int pickerMessageRes(Throwable error) {
        int depth = 0;
        for (Throwable cur = error; cur != null && depth++ < 16; cur = cur.getCause()) {
            if (cur instanceof AdBlockCosmetics.PickerException pe) {
                return pickerReasonRes(pe.reason);
            }
        }
        Throwable root = error;
        while (root != null && root.getCause() != null) root = root.getCause();
        return pickerMessageRes(root == null ? null : root.getMessage());
    }

    static int pickerMessageRes(String message) {
        if (message == null) return R.string.element_action_failed_try_again;
        if (message.startsWith("Error: ")) message = message.substring(7).split("\\n", 2)[0].trim();
        if (AdBlockCosmetics.PickerException.Reason.STYLE_UNAVAILABLE.name().equals(message)) {
            return pickerReasonRes(AdBlockCosmetics.PickerException.Reason.STYLE_UNAVAILABLE);
        }
        if (AdBlockCosmetics.PickerException.Reason.ENTRY_NOT_READY.name().equals(message)) {
            return pickerReasonRes(AdBlockCosmetics.PickerException.Reason.ENTRY_NOT_READY);
        }
        if (AdBlockCosmetics.PickerException.Reason.PICKER_ENDED.name().equals(message)) {
            return pickerReasonRes(AdBlockCosmetics.PickerException.Reason.PICKER_ENDED);
        }
        if (message.contains("Empty selector")) return R.string.empty_selector_select_an_element_again;
        if (message.contains("Invalid selector")) return R.string.invalid_css_selector_edit_it_or_select_another;
        if (message.contains("Selector is too long")) return R.string.selector_too_long_choose_a_more_specific_element;
        if (message.contains("does not match any elements")) return R.string.no_matching_elements_select_another_element;
        if (message.contains("would hide the document or picker")) return R.string.this_would_hide_the_entire_page_select_a;
        if (message.contains("Select an element") || message.contains("Picker is not active")) return R.string.select_an_element_on_the_page_first;
        if (message.contains("Could not build a bounded selector")) return R.string.could_not_generate_a_selector_select_another_element;
        if (message.contains("Preview was cancelled")) return R.string.preview_canceled_try_again;
        if (message.contains("Document URL changed") || message.contains("Selected element changed")) return R.string.the_page_changed_select_an_element_again;
        return R.string.element_action_failed_see_the_module_log_for;
    }

    private static int pickerReasonRes(AdBlockCosmetics.PickerException.Reason reason) {
        return switch (reason) {
            case STYLE_UNAVAILABLE -> R.string.picker_style_unavailable;
            case ENTRY_NOT_READY -> R.string.picker_entry_not_ready;
            case PICKER_ENDED -> R.string.picker_ended;
        };
    }
}
