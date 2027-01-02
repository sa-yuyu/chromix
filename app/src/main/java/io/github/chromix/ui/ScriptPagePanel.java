package io.github.chromix.ui;

import io.github.chromix.core.RemoteUrls;
import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;





import io.github.chromix.script.ScriptDomains;
import io.github.chromix.script.ScriptEngine;
import io.github.chromix.script.ScriptExclusions;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.HostReflection;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Current-page userscript floating panel and per-script exclusion rule editors. */
final class ScriptPagePanel {
    private static final int COMMAND_BATCH = 24;

    private ScriptPagePanel() {}

    static void show(NativeScriptUi ui, ScriptEngine engine, Activity activity) {
        Object tab = ui.activeTab(activity);
        if (tab == null) { ui.pages.openFromPanel(activity, "scripts"); return; }
        Dialog dialog = ui.dialog(activity, string(activity, R.string.scripts_on_this_page), true, ChromeHost.incognito(tab));
        Context context = dialog.getContext();
        ScriptPanelLayout sheet = new ScriptPanelLayout(context);
        NativeScriptUi.PanelHost host = new NativeScriptUi.PanelHost() {
            @Override public boolean isShowing() { return dialog.isShowing(); }
            @Override public void dismiss() { if (dialog.isShowing()) dialog.dismiss(); }
            @Override public void notifyChanged(String message, Runnable reloadAction) {
                NativeUi.snackbar(sheet, message, string(activity, R.string.reload_now), reloadAction);
            }
            @Override public int scrollY() { return sheet.scroll.getScrollY(); }
            @Override public void scrollTo(int y) { sheet.scroll.post(() -> { if (dialog.isShowing()) sheet.scroll.scrollTo(0, y); }); }
        };
        NativeScriptUi.PanelSession session = buildContent(ui, engine, activity, context, sheet.content, host);
        dialog.setOnDismissListener(ignored -> session.cleanup().run());
        if (!sheet.show(activity, dialog)) { session.cleanup().run(); return; }
        session.start().run();
    }

    static NativeScriptUi.PanelSession buildContent(NativeScriptUi ui, ScriptEngine engine,
            Activity activity, Context context, LinearLayout container, NativeScriptUi.PanelHost host) {
        Object tab = ui.activeTab(activity);
        if (tab == null) {
            TextView empty = ui.secondary(container, string(activity, R.string.no_open_tab));
            empty.setPadding(0, NativeScriptUi.dp(context, 8), 0, NativeScriptUi.dp(context, 12));
            Button manage = ui.material.compactOutlinedButton(context);
            manage.setText(string(activity, R.string.manage_userscripts));
            manage.setOnClickListener(v -> { host.dismiss(); ui.pages.openFromPanel(activity, "scripts"); });
            container.addView(manage, new LinearLayout.LayoutParams(-2, -2));
            return new NativeScriptUi.PanelSession(() -> { }, () -> { });
        }
        Object contents = HostReflection.callMethod(tab, "getWebContents");
        String url = ChromeHost.urlSpec(HostReflection.callMethod(tab, "getUrl"));
        String site = RemoteUrls.site(url);
        boolean privateTab = (Boolean) HostReflection.callMethod(tab, "isIncognito");
        boolean incognitoBlocked = privateTab && !ui.store.incognitoScripts();
        Runnable[] request = new Runnable[1];
        Runnable changed = () -> {
            host.notifyChanged(string(activity, R.string.refresh_scripts),
                    () -> ui.reloadTab(activity, tab, contents, host::dismiss));
            if (request[0] != null) request[0].run();
        };
        boolean inMenu = host.inMenu();
        int innerCardFill = NativeUi.dark(context) ? NativeUi.surface(context) : NativeUi.panelSurface(context);
        int badgeFill = NativeUi.dark(context) ? NativeUi.surfaceHighest(context) : NativeUi.surfaceContainer(context);
        LinearLayout siteRow = ui.actions(container);
        if (inMenu) {
            siteRow.setPaddingRelative(NativeUi.dp(context, 6), NativeUi.dp(context, 2),
                    NativeUi.dp(context, 2), NativeUi.dp(context, 8));
            siteRow.setMinimumHeight(NativeUi.dp(context, 44));
        } else if (host.embedded()) {
            siteRow.setBackground(NativeUi.shape(context, NativeUi.surface(context), 20));
            siteRow.setClipToOutline(true);
            siteRow.setPaddingRelative(NativeScriptUi.dp(context, 16), NativeScriptUi.dp(context, 4),
                    NativeScriptUi.dp(context, 4), NativeScriptUi.dp(context, 4));
        }
        String siteTitle = incognitoBlocked ? string(activity, R.string.userscripts_are_disabled_in_incognito_tabs)
                : site.isEmpty() ? string(activity, R.string.scripts_unavailable_on_this_page) : site;
        TextView address;
        TextView siteSub = null;
        if (inMenu) {
            LinearLayout siteTitles = new LinearLayout(context);
            siteTitles.setOrientation(LinearLayout.VERTICAL);
            siteTitles.setPaddingRelative(0, 0, NativeScriptUi.dp(context, 8), 0);
            siteRow.addView(siteTitles, new LinearLayout.LayoutParams(0, -2, 1));
            address = ui.text(siteTitles, siteTitle, 14);
            address.setTextSize(14.5f);
            address.setIncludeFontPadding(false);
            address.setPadding(0, 0, 0, 0);
            address.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            address.setAccessibilityHeading(true);
            address.setMaxLines(incognitoBlocked || site.isEmpty() ? 3 : 1);
            address.setEllipsize(TextUtils.TruncateAt.END);
            if (!site.isEmpty() && !incognitoBlocked) {
                siteSub = ui.secondary(siteTitles, "");
                siteSub.setTextSize(11.5f);
                siteSub.setIncludeFontPadding(false);
                siteSub.setPadding(0, NativeUi.dp(context, 2), 0, 0);
                siteSub.setSingleLine(true);
                siteSub.setEllipsize(TextUtils.TruncateAt.END);
            }
        } else {
            address = ui.text(siteRow, siteTitle, 16);
            address.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            address.setAccessibilityHeading(true);
            address.setPaddingRelative(0, 0, NativeScriptUi.dp(context, 8), 0);
            address.setMaxLines(1);
            address.setEllipsize(TextUtils.TruncateAt.END);
            address.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        }
        String settingsRoute = incognitoBlocked ? "incognito_settings" : "scripts";
        String settingsLabel = incognitoBlocked ? string(activity, R.string.incognito_settings) : string(activity, R.string.userscript_settings);
        if (!site.isEmpty() && !incognitoBlocked) {
            address.setContentDescription(string(activity, R.string.current_site) + site);
            if (inMenu) {
                ui.compactPanelSwitch(siteRow, string(activity, R.string.enable_userscripts_on_this_site),
                        ui.store.allowed("site:" + site), enabled -> {
                            ui.store.policy("site:" + site, enabled); changed.run();
                        });
            } else {
                ui.panelSwitch(siteRow, string(activity, R.string.enable_userscripts_on_this_site),
                        ui.store.allowed("site:" + site), enabled -> {
                            ui.store.policy("site:" + site, enabled); changed.run();
                        });
                if (!privateTab) {
                    ui.iconAction(siteRow, Icon.SEARCH, string(activity, R.string.find_scripts_for_this_site), () -> {
                        host.dismiss();
                        activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(
                                "https://greasyfork.org/scripts/by-site/" + Uri.encode(java.net.URI.create(url).getHost())))
                                .setPackage(activity.getPackageName()));
                    });
                }
            }
        }
        if (!inMenu) {
            ui.iconAction(siteRow, Icon.SETTINGS, settingsLabel, () -> { host.dismiss(); ui.pages.openFromPanel(activity, settingsRoute); });
        }
        TextView summary = ui.secondary(container, string(activity, R.string.reading_script_status));
        if (inMenu) {
            summary.setTextSize(12.5f);
            summary.setGravity(Gravity.CENTER);
            summary.setBackground(NativeUi.shape(context, innerCardFill, 14));
            summary.setPadding(NativeUi.dp(context, 14), NativeUi.dp(context, 14),
                    NativeUi.dp(context, 14), NativeUi.dp(context, 14));
        } else {
            summary.setPaddingRelative(NativeScriptUi.dp(context, host.embedded() ? 16 : 0), NativeScriptUi.dp(context, 8),
                    NativeScriptUi.dp(context, host.embedded() ? 16 : 0), NativeScriptUi.dp(context, host.embedded() ? 4 : 8));
        }
        LinearLayout list = new LinearLayout(context); list.setOrientation(LinearLayout.VERTICAL);
        container.addView(list, new LinearLayout.LayoutParams(-1, -2));
        if (inMenu) {
            LinearLayout footerActions = ui.actions(container);
            ((LinearLayout.LayoutParams) footerActions.getLayoutParams()).topMargin = NativeUi.dp(context, 8);
            if (!site.isEmpty() && !incognitoBlocked && !privateTab) {
                Button findBtn = menuActionButton(ui, context, Icon.SEARCH, R.string.menu_find_scripts, () -> {
                    host.dismiss();
                    activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(
                            "https://greasyfork.org/scripts/by-site/" + Uri.encode(java.net.URI.create(url).getHost())))
                            .setPackage(activity.getPackageName()));
                });
                findBtn.setTooltipText(string(activity, R.string.find_scripts_for_this_site));
                footerActions.addView(findBtn, new LinearLayout.LayoutParams(0, -2, 1));
                Button settingsBtn = menuActionButton(ui, context, Icon.SETTINGS, R.string.menu_script_settings, () -> {
                    host.dismiss(); ui.pages.openFromPanel(activity, settingsRoute);
                });
                LinearLayout.LayoutParams settingsLp = new LinearLayout.LayoutParams(0, -2, 1);
                settingsLp.setMarginStart(NativeUi.dp(context, 8));
                footerActions.addView(settingsBtn, settingsLp);
            } else {
                Button settingsBtn = menuActionButton(ui, context, Icon.SETTINGS,
                        incognitoBlocked ? R.string.incognito_settings : R.string.menu_script_settings, () -> {
                            host.dismiss(); ui.pages.openFromPanel(activity, settingsRoute);
                        });
                footerActions.addView(settingsBtn, new LinearLayout.LayoutParams(0, -2, 1));
            }
        }
        final TextView siteSubtitle = siteSub;
        class PanelRefresh implements Runnable {
            boolean fetching;
            View activeEditor;
            String previous = "";
            final Map<String, Integer> expanded = new HashMap<>();
            @Override public void run() {
                ui.main.removeCallbacks(this);
                if (!host.isShowing()) return;
                if (!ui.current(activity, tab, url)) { host.dismiss(); return; }
                if (fetching) return;
                ScriptEngine.Session candidate = contents == null ? null : engine.session(contents);
                ScriptEngine.Session session = candidate != null
                        && candidate.url.split("#", 2)[0].equals(url.split("#", 2)[0]) ? candidate : null;
                fetching = true;
                Map<String, Integer> requested = Map.copyOf(expanded);
                Consumer<JSONObject> received = snapshot -> {
                    fetching = false;
                    if (!host.isShowing()) return;
                    if (!ui.current(activity, tab, url)) { host.dismiss(); return; }
                    // An expand or collapse can arrive while a previous snapshot is in flight.
                    if (!requested.equals(expanded)) { run(); return; }
                    ui.attempt(context, () -> render(snapshot, session));
                    if (host.isShowing()) ui.main.postDelayed(this, 2500);
                };
                if (session == null || incognitoBlocked) received.accept(null);
                else engine.snapshot(session, requested, received);
            }
            private void render(JSONObject snapshot, ScriptEngine.Session session) {
                // Keep the actual EditText and its selection/IME while the user types.
                if (activeEditor != null) return;
                Map<String, String> sources = session == null ? java.util.Collections.emptyMap() : session.panelSources();
                List<ScriptStore.Entry> entries = new ArrayList<>();
                StringBuilder fingerprint = new StringBuilder().append(expanded).append(snapshot).append(ui.store.allowed("global"))
                        .append(ui.store.allowed("site:" + site));
                for (ScriptStore.Entry entry : ui.store.all()) {
                    boolean started = sources.containsKey(entry.id);
                    if (!entry.script.matches(url) && !started) continue;
                    entries.add(entry);
                    fingerprint.append(entry.id).append(entry.enabled).append(entry.updatedAt).append(entry.sourceUrl)
                            .append(entry.script.source.hashCode()).append(started)
                            .append(ui.store.excluded(entry.id, url));
                }
                String next = fingerprint.toString();
                if (next.equals(previous)) return;
                previous = next;
                int scrollY = host.scrollY();
                list.removeAllViews(); int running = 0;
                JSONArray states = snapshot == null ? null : snapshot.optJSONArray("scripts");
                for (int index = 0; index < entries.size(); index++) {
                    ScriptStore.Entry e = entries.get(index);
                    boolean started = sources.containsKey(e.id);
                    boolean sameSource = !started || e.script.source.equals(sources.get(e.id));
                    JSONObject state = null;
                    if (states != null) for (int i = 0; i < states.length(); i++) {
                        JSONObject candidate = states.optJSONObject(i);
                        if (candidate != null && e.id.equals(candidate.optString("id"))) state = candidate;
                    }
                    String status = string(activity, R.string.reload_the_page_to_inject_this_script);
                    String brief = string(activity, R.string.reload_required);
                    if (state != null && "unconfirmed".equals(state.optString("status"))) {
                        status = string(activity, R.string.script_injection_unconfirmed);
                        brief = string(activity, R.string.injection_failed);
                    } else if (state != null) {
                        String phase = state.optString("status");
                        if ("injected".equals(phase)) running++;
                        status = "injected".equals(phase) ? string(activity, R.string.loaded) : "error".equals(phase)
                                ? string(activity, R.string.script_error) + state.optString("error") : string(activity, R.string.waiting_to_run);
                        brief = "injected".equals(phase) ? string(activity, R.string.loaded) : "error".equals(phase) ? string(activity, R.string.error) : string(activity, R.string.waiting);
                    }
                    boolean excluded = ui.store.excluded(e.id, url)
                            || started && ui.store.excluded(e.id, session.initialUrl);
                    boolean frameRunnable = state != null && state.optBoolean("runnable");
                    boolean runnable = !incognitoBlocked && (frameRunnable || !excluded && ui.store.runnable(e, started ? session.initialUrl : url));
                    if (state != null && state.optInt("instances") > 1) status += " · " + state.optInt("instances") + string(activity, R.string.frames);
                    if (runnable && state != null && !e.script.matches(url)) status += string(activity, R.string.running_in_the_current_document);
                    if (!runnable) {
                        status = incognitoBlocked ? string(activity, R.string.disabled_in_incognito) : !ui.store.allowed("global") ? string(activity, R.string.userscripts_disabled_globally)
                                : !e.enabled ? string(activity, R.string.script_disabled) : !ui.store.allowed("site:" + site) ? string(activity, R.string.userscripts_disabled_on_this_site)
                                : excluded ? string(activity, R.string.disabled_by_an_exclusion_rule)
                                : !e.script.limitations.isEmpty() ? string(activity, R.string.unsupported_label)
                                        + String.join(string(activity, R.string.script_list_separator), e.script.limitations)
                                : string(activity, R.string.disabled_label);
                        brief = incognitoBlocked ? string(activity, R.string.off_in_incognito) : !ui.store.allowed("global") || !e.enabled ? string(activity, R.string.disabled_label)
                                : !ui.store.allowed("site:" + site) ? string(activity, R.string.off_on_this_site)
                                : excluded ? string(activity, R.string.excluded)
                                : !e.script.limitations.isEmpty() ? string(activity, R.string.unsupported_label_text) : string(activity, R.string.disabled_label);
                        if (state != null) status += string(activity, R.string.stops_after_reload);
                    }
                    if (!sameSource) { status = string(activity, R.string.source_changed_reload_the_page); brief = string(activity, R.string.reload_required); }
                    LinearLayout entry = new LinearLayout(context); entry.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams entryLp = new LinearLayout.LayoutParams(-1, -2);
                    if (inMenu) {
                        entry.setBackground(NativeUi.groupedItemShape(context, innerCardFill, index, entries.size(), 14, 4));
                        entry.setClipToOutline(true);
                        entry.setPaddingRelative(NativeUi.dp(context, 10), 0, NativeUi.dp(context, 2), 0);
                        entryLp.topMargin = NativeUi.dp(context, index == 0 ? 0 : 2);
                    } else {
                        entry.setBackground(NativeUi.groupedItemShape(context, NativeUi.surface(context), index, entries.size()));
                        entry.setClipToOutline(true);
                        entry.setPaddingRelative(NativeUi.dp(context, 16), 0, NativeUi.dp(context, 12), 0);
                        entryLp.topMargin = NativeUi.dp(context, index == 0 ? 0 : 2);
                    }
                    list.addView(entry, entryLp);
                    int rowHeight = NativeScriptUi.dp(context, inMenu ? 54 : 56);
                    LinearLayout row = ui.actions(entry);
                    row.setMinimumHeight(rowHeight);
                    LinearLayout trigger = ui.actions(row);
                    trigger.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                    trigger.setMinimumHeight(rowHeight);
                    boolean injected = state != null && "injected".equals(state.optString("status")) && runnable && sameSource;
                    boolean errored = state != null && "error".equals(state.optString("status"));
                    boolean pending = !sameSource || (runnable && state != null && !"injected".equals(state.optString("status")));
                    int primaryInk = NativeUi.color(context, android.R.attr.textColorPrimary);
                    int secondaryInk = NativeUi.color(context, android.R.attr.textColorSecondary);

                    FrameLayout badgeBox = new FrameLayout(context);
                    badgeBox.setBackground(NativeUi.shape(context,
                            injected ? NativeUi.secondaryContainer(context) : badgeFill, 10));
                    badgeBox.setClipToOutline(true);
                    badgeBox.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    ImageView fallback = new ImageView(context);
                    ChromeUiIcon fallbackGlyph = new ChromeUiIcon(context, Icon.SCRIPTS, 16);
                    fallbackGlyph.setTint(runnable || e.enabled
                            ? NativeUi.accent(context)
                            : ((secondaryInk & 0x00FFFFFF) | 0xA8000000));
                    fallback.setImageDrawable(fallbackGlyph);
                    fallback.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    int fallbackPx = NativeScriptUi.dp(context, 16);
                    badgeBox.addView(fallback, new FrameLayout.LayoutParams(fallbackPx, fallbackPx, Gravity.CENTER));
                    ImageView icon = new ImageView(context);
                    icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    int iconPx = NativeScriptUi.dp(context, 20);
                    badgeBox.addView(icon, new FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER));
                    int badgePx = NativeScriptUi.dp(context, 32);
                    LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(badgePx, badgePx);
                    badgeLp.gravity = Gravity.CENTER_VERTICAL;
                    badgeLp.setMarginEnd(NativeScriptUi.dp(context, 10));
                    trigger.addView(badgeBox, badgeLp);
                    ui.icons.bind(icon, e.script, e.sourceUrl, fallback);

                    LinearLayout labels = trigger;
                    if (inMenu) {
                        labels = new LinearLayout(context);
                        labels.setOrientation(LinearLayout.VERTICAL);
                        trigger.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
                    }
                    TextView name = ui.text(labels, e.script.displayName(ModuleStrings.locale(activity)), inMenu ? 14 : 15);
                    name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                    name.setIncludeFontPadding(false);
                    name.setSingleLine(true); name.setEllipsize(TextUtils.TruncateAt.END);
                    name.setPadding(0, 0, NativeScriptUi.dp(context, inMenu ? 6 : 8), 0);
                    name.setTextColor(runnable || e.enabled ? primaryInk : ((primaryInk & 0x00FFFFFF) | 0xAD000000));
                    name.setLayoutParams(inMenu ? new LinearLayout.LayoutParams(-1, -2)
                            : new LinearLayout.LayoutParams(0, -2, 1));

                    TextView statusView;
                    if (inMenu) {
                        int dotColor = injected ? NativeUi.success(context)
                                : errored ? NativeUi.error(context)
                                : pending ? NativeUi.warning(context) : 0;
                        int statusInk = injected ? NativeUi.success(context)
                                : errored ? NativeUi.error(context) : secondaryInk;
                        LinearLayout statusRow = new LinearLayout(context);
                        statusRow.setOrientation(LinearLayout.HORIZONTAL);
                        statusRow.setGravity(Gravity.CENTER_VERTICAL);
                        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(-1, -2);
                        srLp.topMargin = NativeUi.dp(context, 2);
                        labels.addView(statusRow, srLp);
                        if (dotColor != 0) {
                            View dot = new View(context);
                            dot.setBackground(NativeUi.shape(context, dotColor, 3));
                            dot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                            int dotPx = NativeUi.dp(context, 5);
                            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotPx, dotPx);
                            dotLp.setMarginEnd(NativeUi.dp(context, 5));
                            statusRow.addView(dot, dotLp);
                        }
                        statusView = ui.secondary(statusRow, brief);
                        statusView.setTextSize(11.5f);
                        statusView.setTextColor(statusInk);
                        statusView.setIncludeFontPadding(false);
                        statusView.setSingleLine(true); statusView.setEllipsize(TextUtils.TruncateAt.END);
                        statusView.setPadding(0, 0, 0, 0);
                    } else {
                        statusView = ui.secondary(labels, brief); statusView.setTextSize(12);
                        statusView.setSingleLine(true); statusView.setEllipsize(TextUtils.TruncateAt.END);
                        statusView.setMaxWidth(NativeScriptUi.dp(context, 64));
                        statusView.setPadding(0, 0, 0, 0);
                    }
                    ImageView disclosure = new ImageView(context);
                    int chevronSize = inMenu ? 14 : 16;
                    ChromeUiIcon chevron = new ChromeUiIcon(context, Icon.EXPAND, chevronSize);
                    chevron.setTint(inMenu ? ((secondaryInk & 0x00FFFFFF) | 0x99000000) : secondaryInk);
                    disclosure.setImageDrawable(chevron);
                    disclosure.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    LinearLayout.LayoutParams disclosureParams = new LinearLayout.LayoutParams(
                            NativeScriptUi.dp(context, chevronSize), NativeScriptUi.dp(context, chevronSize));
                    disclosureParams.setMarginStart(NativeScriptUi.dp(context, 4));
                    disclosureParams.setMarginEnd(NativeScriptUi.dp(context, inMenu ? 4 : 8));
                    trigger.addView(disclosure, disclosureParams);
                    String toggleLabel = string(activity, R.string.enable_script)
                            + e.script.displayName(ModuleStrings.locale(activity));
                    if (inMenu) {
                        ui.compactPanelSwitch(row, toggleLabel, e.enabled, enabled -> {
                            ui.store.enable(e.id, enabled); changed.run();
                        });
                    } else {
                        ui.panelSwitch(row, toggleLabel, e.enabled, enabled -> {
                            ui.store.enable(e.id, enabled); changed.run();
                        });
                    }
                    LinearLayout rules = new LinearLayout(context); rules.setOrientation(LinearLayout.VERTICAL);
                    rules.setPadding(NativeScriptUi.dp(context, 8), 0, NativeScriptUi.dp(context, 8), NativeScriptUi.dp(context, 12));
                    entry.addView(rules, new LinearLayout.LayoutParams(-1, -2)); rules.setVisibility(View.GONE);
                    LinearLayout commands = new LinearLayout(context); commands.setOrientation(LinearLayout.VERTICAL);
                    commands.setPadding(NativeScriptUi.dp(context, 12), 0, NativeScriptUi.dp(context, 8), NativeScriptUi.dp(context, 8));
                    if (inMenu) {
                        View topLine = new View(context);
                        topLine.setBackgroundColor(NativeUi.divider(context));
                        LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(-1, Math.max(1, NativeUi.dp(context, 1)));
                        lineLp.bottomMargin = NativeUi.dp(context, 4);
                        commands.addView(topLine, lineLp);
                    }
                    entry.addView(commands, new LinearLayout.LayoutParams(-1, -2));
                    if (!status.equals(brief)) {
                        TextView detail = ui.secondary(commands, status);
                        detail.setPadding(0, NativeScriptUi.dp(context, 4), 0, NativeScriptUi.dp(context, 8));
                    }
                    JSONArray menus = runnable && sameSource && state != null && session != null
                            ? state.optJSONArray("menus") : null;
                    int commandCount = menus == null ? 0 : state.optInt("menuCount");
                    if (expanded.containsKey(e.id) && commandCount > 0) {
                        ScriptCommandLayout commandItems = new ScriptCommandLayout(context);
                        commands.addView(commandItems, new LinearLayout.LayoutParams(-1, -2));
                        for (int i = 0; i < menus.length(); i++) {
                            JSONObject command = menus.optJSONObject(i); if (command == null) continue;
                            TextView item = ui.text(commandItems, command.optString("title"), 14);
                            item.setPadding(NativeScriptUi.dp(context, 8), NativeScriptUi.dp(context, 8),
                                    NativeScriptUi.dp(context, 8), NativeScriptUi.dp(context, 8));
                            item.setMinHeight(NativeScriptUi.dp(context, 48)); item.setGravity(Gravity.CENTER_VERTICAL);
                            item.setMinWidth(NativeScriptUi.dp(context, 48));
                            item.setLayoutParams(new ViewGroup.LayoutParams(-2, -2));
                            ChromeUiIcon arrow = new ChromeUiIcon(context, Icon.COMMAND);
                            arrow.setTintList(item.getTextColors());
                            arrow.setBounds(0, 0, NativeScriptUi.dp(context, 18), NativeScriptUi.dp(context, 18));
                            item.setCompoundDrawablesRelative(arrow, null, null, null);
                            item.setCompoundDrawablePadding(NativeScriptUi.dp(context, 12));
                            ui.icons.bind(item, command.optString("icon"), arrow);
                            String hint = command.optString("hint");
                            item.setTooltipText(hint.isEmpty() ? command.optString("title") : hint);
                            if (!hint.isEmpty()) item.setContentDescription(command.optString("title") + "，" + hint);
                            ui.selectable(item);
                            item.setOnClickListener(view -> ui.attempt(context, () -> {
                                if (!ui.current(activity, tab, url)) { host.dismiss(); return; }
                                engine.command(session, e.id, command.optString("id"), command.optString("frame"), ok -> {
                                    if (ok) {
                                        if (command.optBoolean("autoClose", true)) host.dismiss();
                                        else run();
                                    } else ui.toast(context, string(activity, R.string.command_failed_the_page_changed_the_script_was));
                                });
                            }));
                        }
                        if (menus.length() < commandCount) {
                            ui.button(commands, string(activity, R.string.load_more_commands), () -> {
                                expanded.put(e.id, menus.length() + COMMAND_BATCH);
                                run();
                            });
                        }
                    }
                    if (commandCount == 0) ui.secondary(commands, runnable && sameSource && state != null
                            ? string(activity, R.string.no_commands_registered) : string(activity, R.string.no_available_commands));
                    String description = e.script.displayName(ModuleStrings.locale(activity)) + "，" + status + "，" + commandCount + string(activity, R.string.commands);
                    Runnable showCommands = () -> {
                        boolean open = expanded.containsKey(e.id);
                        ListUi.reveal(commands, open);
                        disclosure.animate().cancel();
                        if (disclosure.isAttachedToWindow() && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                            disclosure.animate().rotation(open ? 180f : 0f).setDuration(160)
                                    .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
                        } else {
                            disclosure.setRotation(open ? 180f : 0f);
                        }
                        trigger.setContentDescription(description + (open ? string(activity, R.string.collapse_commands) : string(activity, R.string.expand_commands)));
                    };
                    if (!site.isEmpty()) trigger.setOnLongClickListener(view -> {
                        ui.attempt(context, () -> {
                            if (!ui.current(activity, tab, url)) { host.dismiss(); return; }
                            if (activeEditor == rules) return;
                            if (activeEditor != null) { ui.hideKeyboard(activeEditor); activeEditor.setVisibility(View.GONE); }
                            activeEditor = rules;
                            Integer restoreCommands = expanded.remove(e.id);
                            showCommands.run();
                            rules.removeAllViews(); rules.setVisibility(View.VISIBLE);
                            Runnable close = () -> {
                                ui.hideKeyboard(rules); rules.setVisibility(View.GONE); activeEditor = null;
                                if (restoreCommands != null) expanded.put(e.id, restoreCommands);
                                showCommands.run(); previous = ""; run();
                            };
                            EditText input = exclusionEditor(ui, rules, e.id, url, changed, close);
                            input.requestFocus();
                            input.post(() -> input.requestRectangleOnScreen(new android.graphics.Rect(0, 0, input.getWidth(), input.getHeight())));
                        });
                        // View performs the standard long-press haptic after this gesture is consumed.
                        return true;
                    });
                    if (!site.isEmpty()) trigger.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                        @Override public void onInitializeAccessibilityNodeInfo(View hostView,
                                android.view.accessibility.AccessibilityNodeInfo info) {
                            super.onInitializeAccessibilityNodeInfo(hostView, info);
                            info.addAction(new android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                                    android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK, string(activity, R.string.exclude)));
                        }
                    });
                    ui.selectable(trigger);
                    trigger.setOnClickListener(view -> {
                        if (activeEditor == rules) {
                            ui.hideKeyboard(rules); rules.setVisibility(View.GONE); activeEditor = null; previous = "";
                        }
                        if (expanded.remove(e.id) == null) expanded.put(e.id, COMMAND_BATCH);
                        else showCommands.run();
                        run();
                    });
                    showCommands.run();
                }
                summary.setText(entries.isEmpty() ? string(activity, R.string.no_matching_scripts_for_this_url) : string(activity, R.string.matching_scripts) + entries.size() + string(activity, R.string.loaded_label) + running);
                if (!ui.store.allowed("global")) summary.append(string(activity, R.string.disabled_globally_label));
                if (host.embedded() && !inMenu) {
                    summary.setPaddingRelative(NativeScriptUi.dp(context, 16), NativeScriptUi.dp(context, 8),
                            NativeScriptUi.dp(context, 16), NativeScriptUi.dp(context, entries.isEmpty() ? 2 : 8));
                }
                if (inMenu) {
                    String runningText = ModuleStrings.forHost(context).getString(R.string.menu_running, running, entries.size());
                    host.badge(String.format(ModuleStrings.locale(context), "%d", running), runningText);
                    if (siteSubtitle != null) {
                        siteSubtitle.setText(!ui.store.allowed("global") ? string(activity, R.string.disabled_globally)
                                : !ui.store.allowed("site:" + site) ? string(activity, R.string.paused_on_this_site)
                                : runningText);
                    }
                    boolean showSummary = entries.isEmpty() || !ui.store.allowed("global");
                    summary.setVisibility(showSummary ? View.VISIBLE : View.GONE);
                    if (summary.getLayoutParams() instanceof LinearLayout.LayoutParams sumLp) {
                        sumLp.bottomMargin = showSummary && !entries.isEmpty() ? NativeUi.dp(context, 6) : 0;
                        summary.setLayoutParams(sumLp);
                    }
                }
                host.scrollTo(scrollY);
            }
        }
        PanelRefresh refresh = new PanelRefresh(); request[0] = refresh;
        return new NativeScriptUi.PanelSession(refresh, () -> ui.main.removeCallbacks(refresh));
    }

    private static Button menuActionButton(NativeScriptUi ui, Context context, Icon icon, int textRes, Runnable action) {
        Button btn = ui.material.outlinedButton(context);
        btn.setText(string(context, textRes));
        btn.setTextSize(13);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        ChromeUiIcon glyph = new ChromeUiIcon(context, icon, 16);
        glyph.setTintList(btn.getTextColors());
        int px = NativeScriptUi.dp(context, 16);
        glyph.setBounds(0, 0, px, px);
        btn.setCompoundDrawablesRelative(glyph, null, null, null);
        btn.setCompoundDrawablePadding(NativeScriptUi.dp(context, 6));
        btn.setPaddingRelative(NativeScriptUi.dp(context, 12), 0, NativeScriptUi.dp(context, 12), 0);
        btn.setOnClickListener(v -> action.run());
        return btn;
    }

    static void editExclusion(NativeScriptUi ui, Activity activity, String id, String previous, Runnable saved) {
        String title = previous == null ? string(activity, R.string.add_exclusion) : string(activity, R.string.edit_exclusion);
        Dialog dialog = ui.dialog(activity, title, false);
        dialog.setCanceledOnTouchOutside(false);
        Context ctx = dialog.getContext();
        LinearLayout layout = NativeUi.dialogContainer(ctx);
        layout.addView(NativeUi.dialogTitle(ctx, title, false), new LinearLayout.LayoutParams(-1, -2));

        final NativeUi.OutlinedField[] fieldRef = new NativeUi.OutlinedField[1];
        NativeUi.OutlinedField field = ui.material.outlinedField(
                ctx,
                string(activity, R.string.exclusion_rule),
                string(activity, R.string.example_com_or_regex),
                "",
                true,
                string(activity, R.string.paste),
                () -> NativeUi.pasteToField(activity, fieldRef[0], false));
        fieldRef[0] = field;
        EditText input = field.input;
        input.setSelectAllOnFocus(false);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setText(previous == null ? "" : previous);
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(-1, -2);
        inputLp.topMargin = NativeScriptUi.dp(ctx, 16);
        layout.addView(field.root, inputLp);

        Runnable save = () -> {
            try {
                ui.store.replaceExclusion(id, previous, input.getText().toString());
            } catch (RuntimeException failure) {
                field.setError(failure.getMessage()); input.requestFocus(); return;
            }
            ui.hideKeyboard(input); dialog.dismiss(); saved.run();
        };
        LinearLayout buttons = NativeUi.dialogActions(ctx, false);
        LinearLayout.LayoutParams buttonsLp = new LinearLayout.LayoutParams(-1, -2);
        buttonsLp.topMargin = NativeScriptUi.dp(ctx, 20);
        layout.addView(buttons, buttonsLp);
        Button cancel = ui.material.tonalButton(ctx); cancel.setText(string(activity, R.string.cancel));
        cancel.setOnClickListener(v -> { ui.hideKeyboard(input); dialog.dismiss(); });
        buttons.addView(cancel, new LinearLayout.LayoutParams(-2, -2));
        Button saveBtn = ui.material.button(ctx, true); saveBtn.setText(previous == null ? string(activity, R.string.add) : string(activity, R.string.save));
        saveBtn.setOnClickListener(v -> save.run());
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(-2, -2);
        buttons.addView(saveBtn, saveLp);
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
            save.run(); return true;
        });
        NativeUi.presentDialog(activity, dialog, layout, NativeUi.DIALOG_WIDE);
        input.requestFocus(); input.setSelection(input.length());
    }

    static void exclusionRules(NativeScriptUi ui, LinearLayout parent, String id, Consumer<String> edit, Runnable changed) {
        Context context = parent.getContext();
        List<String> rules = ui.store.exclusions(id).rules;
        List<String> legacy = ui.store.legacyExcludedSites(id);
        if (rules.isEmpty() && legacy.isEmpty()) ui.secondary(parent, string(context, R.string.no_custom_exclusions));
        for (String rule : rules) {
            LinearLayout row = ui.actions(parent);
            TextView text = ui.text(row, rule, 13); text.setMaxLines(2); text.setEllipsize(TextUtils.TruncateAt.END);
            text.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            text.setMinHeight(NativeScriptUi.dp(context, 48)); text.setGravity(Gravity.CENTER_VERTICAL);
            text.setTooltipText(rule); text.setContentDescription(string(context, R.string.edit_exclusion_label) + rule); ui.selectable(text);
            text.setOnClickListener(view -> ui.attempt(context, () -> edit.accept(rule)));
            ui.iconAction(row, Icon.DELETE, string(context, R.string.delete_exclusion) + rule, () -> {
                ui.store.removeExclusion(id, rule); changed.run();
            });
        }
        for (String host : legacy) {
            LinearLayout row = ui.actions(parent);
            TextView text = ui.text(row, host + string(context, R.string.legacy_site_exclusion), 13);
            text.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            ui.iconAction(row, Icon.DELETE, string(context, R.string.remove_legacy_exclusion) + host, () -> {
                ui.store.policy("script:" + id + ":" + host, true); changed.run();
            });
        }
    }

    /** Shared native editor; opening it never changes a rule. Shortcut buttons save immediately. */
    private static EditText exclusionEditor(NativeScriptUi ui, LinearLayout parent, String id, String url,
            Runnable saved, Runnable cancelled) {
        Context context = parent.getContext();
        TextView label = ui.text(parent, string(context, R.string.exclusion_rule), 14); label.setAccessibilityHeading(true);
        LinearLayout shortcuts = ui.actions(parent);
        NativeUi.OutlinedField field = ui.material.outlinedField(
                context, string(context, R.string.rules), string(context, R.string.example_com_or_regex), "", true, null, null);
        EditText input = field.input;
        input.setTextSize(14);
        input.setSelectAllOnFocus(false);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        LinearLayout.LayoutParams fieldLp = new LinearLayout.LayoutParams(-1, -2);
        fieldLp.topMargin = NativeScriptUi.dp(context, 8);
        parent.addView(field.root, fieldLp);
        LinearLayout list = new LinearLayout(context); list.setOrientation(LinearLayout.VERTICAL);
        class RuleEditor {
            String editing;
            Button submit;
            void reset() {
                editing = null; input.setText(""); field.setError(null); submit.setText(string(context, R.string.add));
            }
            void edit(String rule) {
                editing = rule; input.setText(rule); field.setError(null); submit.setText(string(context, R.string.save_changes));
                input.requestFocus(); input.setSelection(input.length());
                input.post(() -> input.requestRectangleOnScreen(
                        new android.graphics.Rect(0, 0, input.getWidth(), input.getHeight())));
            }
            void refresh() {
                list.removeAllViews();
                if (ui.store.exclusions(id).rules.isEmpty() && ui.store.legacyExcludedSites(id).isEmpty()) return;
                exclusionRules(ui, list, id, this::edit, () -> {
                    if (editing != null && !ui.store.exclusions(id).rules.contains(editing)) reset();
                    refresh(); saved.run();
                });
            }
            void save(String value) {
                try { ui.store.replaceExclusion(id, editing, value); }
                catch (RuntimeException failure) {
                    field.setError(failure.getMessage()); input.requestFocus(); return;
                }
                ui.hideKeyboard(input); reset(); refresh(); saved.run();
            }
        }
        RuleEditor editor = new RuleEditor();
        if (url != null) {
            try { input.setText(ScriptExclusions.defaultRule(url)); }
            catch (IllegalArgumentException invalid) { field.setError(string(context, R.string.enter_the_specific_path_to_exclude_this_url)); }
            String host = RemoteUrls.site(url), domain = ScriptDomains.registrable(host);
            List<String> hosts = new ArrayList<>(); hosts.add(host);
            if (!domain.isEmpty()) hosts.add("*." + domain);
            for (String target : hosts) {
                Button shortcut = ui.material.button(context);
                shortcut.setText(target); shortcut.setTextSize(12); shortcut.setAllCaps(false);
                shortcut.setMaxLines(2); shortcut.setEllipsize(TextUtils.TruncateAt.END);
                shortcut.setMinWidth(0); shortcut.setMinimumWidth(0);
                shortcut.setMinHeight(NativeScriptUi.dp(context, 48));
                shortcut.setPadding(NativeScriptUi.dp(context, 10), NativeScriptUi.dp(context, 6),
                        NativeScriptUi.dp(context, 10), NativeScriptUi.dp(context, 6));
                String rule = "*://" + target + "/*";
                shortcut.setContentDescription(string(context, R.string.exclude_label) + rule); shortcut.setTooltipText(rule);
                shortcut.setOnClickListener(view -> editor.save(rule));
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
                params.setMarginEnd(NativeScriptUi.dp(context, 4)); shortcuts.addView(shortcut, params);
            }
        } else shortcuts.setVisibility(View.GONE);
        LinearLayout buttons = ui.actions(parent);
        editor.submit = ui.button(buttons, string(context, R.string.add), true, () -> editor.save(input.getText().toString()));
        ui.button(buttons, string(context, R.string.close), () -> { ui.hideKeyboard(input); cancelled.run(); });
        input.setOnEditorActionListener((view, action, event) -> {
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                editor.save(input.getText().toString()); return true;
            }
            return false;
        });
        parent.addView(list, new LinearLayout.LayoutParams(-1, -2)); editor.refresh();
        return input;
    }
}
