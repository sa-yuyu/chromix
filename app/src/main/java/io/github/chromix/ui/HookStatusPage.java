// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.core.DiagnosticMessages;
import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;





import io.github.chromix.adblock.AdBlockHookStatus;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.NativeDevToolsBridge;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Scannable M3 Expressive status page for Java hooks, native bridge, and AdBlock runtime entries. */
public final class HookStatusPage {
    record Item(String title, String summary, String details, HookStatus.Health health, String badge) { }
    record HealthCounts(int ok, int pending, int degraded, int errors, int done, int inactive) { }

    final View root;
    private final ChromeSettingsPages.Page page;
    private final Activity activity;
    private final Context context;
    private final NativeUi material;
    private final NativeScriptUi ui;
    private final LinearLayout contents;

    HookStatusPage(ChromeSettingsPages.Page page, NativeScriptUi ui) {
        this.page = page;
        this.activity = page.activity;
        this.context = NativeUi.settingsContext(activity);
        this.material = ui.material;
        this.ui = ui;

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(NativeUi.surface(context));
        scroll.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        scroll.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);

        contents = new LinearLayout(context);
        contents.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(contents, new ScrollView.LayoutParams(-1, -2));

        root = NativeScriptUi.settingsFrame(context, scroll,
                (left, right) -> contents.setPadding(left, dp(12), right, dp(20)));

        Runnable previousSave = page.saveState;
        page.saveState = () -> {
            previousSave.run();
            page.args.putInt("hook_status_scroll_y", scroll.getScrollY());
        };
        page.refresh = () -> {
            if (!page.leaving && !activity.isFinishing() && !activity.isDestroyed()) refresh(false);
        };
        refresh(false);
        scroll.post(() -> scroll.scrollTo(0, page.args.getInt("hook_status_scroll_y")));
    }

    private ChromeCompatibility refresh(boolean announce) {
        ChromeCompatibility snapshot = ChromeCompatibility.inspect(ui);

        List<Item> coreItems = new ArrayList<>();
        List<Item> chromeItems = new ArrayList<>();
        List<Item> settingsItems = new ArrayList<>();
        List<Item> initItems = new ArrayList<>();
        List<Item> adItems = new ArrayList<>();
        List<Item> errorItems = new ArrayList<>();

        if (snapshot.bridge() != HookStatus.Health.OFF) coreItems.add(nativeBridgeItem(snapshot.bridge()));
        for (var capability : snapshot.capabilities()) {
            String summary = string(context, capability.summary());
            Item item = new Item(string(context, capability.title()), summary, summary, capability.health(),
                    string(context, badgeFor(capability.health())));
            switch (capability.bucket()) {
                case "adblock" -> adItems.add(item);
                case "chrome" -> chromeItems.add(item);
                case "settings" -> settingsItems.add(item);
                case "init" -> initItems.add(item);
                default -> coreItems.add(item);
            }
        }
        for (HookStatus.Entry entry : snapshot.hooks()) {
            boolean off = entry.health == HookStatus.Health.OFF;
            Item item = new Item(string(context, entry.titleResource),
                    off ? string(context, R.string.disabled) : diagnostic(entry.summary()),
                    off ? string(context, R.string.disabled) : diagnostic(entry.details()),
                    entry.health, string(context, badgeFor(entry.health)));
            switch (bucket(entry)) {
                case "init" -> initItems.add(item);
                case "core" -> coreItems.add(item);
                case "chrome" -> chromeItems.add(item);
                default -> settingsItems.add(item);
            }
        }
        for (AdBlockHookStatus.Entry entry : snapshot.ads()) {
            adItems.add(new Item(adTitle(entry), diagnostic(entry.summary()), diagnostic(entry.summary()) + "\n" + diagnostic(entry.details()),
                    entry.health(), string(context, badgeFor(entry.health()))));
        }

        List<Item> all = new ArrayList<>(coreItems.size() + adItems.size() + chromeItems.size()
                + settingsItems.size() + initItems.size());
        all.addAll(coreItems);
        all.addAll(adItems);
        all.addAll(chromeItems);
        all.addAll(settingsItems);
        all.addAll(initItems);
        HealthCounts counts = countHealth(all);
        for (Item item : all) {
            if (item.health == HookStatus.Health.DEGRADED || item.health == HookStatus.Health.ERROR) {
                errorItems.add(item);
            }
        }

        String headline = counts.errors() > 0 ? string(context, R.string.detected) + counts.errors() + string(context, R.string.errors)
                : counts.pending() > 0 ? string(context, R.string.running) + counts.pending() + string(context, R.string.pending)
                : counts.degraded() > 0 ? string(context, R.string.running) + counts.degraded() + string(context, R.string.degraded_count)
                : counts.ok() > 0 ? string(context, R.string.all_entry_points_healthy) : string(context, R.string.no_active_entry_points);
        HookStatus.Health overall = overallHealth(counts.ok(), counts.pending(), counts.degraded(), counts.errors());

        contents.removeAllViews();


        // 1. Health Summary Hero Card
        LinearLayout hero = new LinearLayout(context);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(NativeUi.shape(context, NativeUi.groupSurface(context), 20));
        hero.setPaddingRelative(dp(16), dp(16), dp(16), dp(12));
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(-1, -2);
        heroLp.bottomMargin = dp(14);

        LinearLayout headlineRow = new LinearLayout(context);
        headlineRow.setOrientation(LinearLayout.HORIZONTAL);
        headlineRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot = statusDot(overall, 10);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dotLp.setMarginEnd(dp(10));
        headlineRow.addView(dot, dotLp);
        TextView titleView = label(headline, 18, true, headlineColor(overall));
        headlineRow.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1));
        hero.addView(headlineRow, new LinearLayout.LayoutParams(-1, -2));

        StringBuilder metrics = new StringBuilder();
        metrics.append(string(context, R.string.ok)).append(counts.ok())
                .append(string(context, R.string.pending_label)).append(counts.pending());
        if (counts.degraded() > 0) metrics.append(string(context, R.string.degraded_label)).append(counts.degraded());
        metrics.append(string(context, R.string.errors_label)).append(counts.errors());
        if (counts.done() > 0) metrics.append(string(context, R.string.finished)).append(counts.done());
        if (counts.inactive() > 0) metrics.append(string(context, R.string.inactive_label)).append(counts.inactive());
        TextView metricView = label(metrics.toString(), 13, false, secondary());
        LinearLayout.LayoutParams metricLp = new LinearLayout.LayoutParams(-1, -2);
        metricLp.topMargin = dp(6);
        hero.addView(metricView, metricLp);

        LinearLayout actions = NativeUi.dialogActions(context, false);
        actions.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(10);

        Button checkBtn = material.compactPrimaryButton(context);
        checkBtn.setText(string(context, R.string.check_again));
        checkBtn.setOnClickListener(v -> refresh(true));
        LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(-2, -2);
        actions.addView(checkBtn, checkLp);

        Button copyBtn = material.compactOutlinedButton(context);
        copyBtn.setText(string(context, R.string.copy_report));
        copyBtn.setOnClickListener(v -> copyFullReport());
        actions.addView(copyBtn, new LinearLayout.LayoutParams(-2, -2));

        hero.addView(actions, actLp);
        contents.addView(hero, heroLp);

        // Pinned failures and fallbacks.
        if (!errorItems.isEmpty()) {
            addRows(contents, errorItems);
        }

        // 3. Compact Runtime Environment Card
        addSectionHeader(string(context, R.string.runtime_environment), NativeUi.accent(context));
        String envText = diagnostic(HookStatus.runtimeCore()) + "\nChrome: " + ChromeCompatibility.version(activity);
        TextView envCard = label(envText, 13, false, secondary());
        envCard.setLineSpacing(0f, 1.35f);
        envCard.setTextIsSelectable(true);
        envCard.setBackground(NativeUi.shape(context, NativeUi.groupSurface(context), 20));
        envCard.setPaddingRelative(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams envLp = new LinearLayout.LayoutParams(-1, -2);
        envLp.bottomMargin = dp(16);
        contents.addView(envCard, envLp);

        // 4. Consolidated 5 Expressive Groups
        addSection("core", R.string.browser_and_core, coreItems);
        addSection("adblock", R.string.ad_blocking_hooks, adItems);
        addSection("chrome", R.string.chrome_enhancements, chromeItems);
        addSection("settings", R.string.settings_and_system, settingsItems);
        addSection("startup", R.string.startup, initItems);

        if (announce) {
            NativeUi.snackbar(root, string(context, R.string.checked) + headline, null, null);
        }
        return snapshot;
    }

    private void addSection(String id, int titleId, List<Item> items) {
        items.removeIf(item -> item.health == HookStatus.Health.ERROR || item.health == HookStatus.Health.DEGRADED);
        if (items.isEmpty()) return;
        String key = "hooks_expanded_" + id;
        LinearLayout section = new LinearLayout(context);
        section.setOrientation(LinearLayout.VERTICAL);
        contents.addView(section, new LinearLayout.LayoutParams(-1, -2));
        String title = string(context, titleId) + " · " + items.size();
        TextView heading = label(title, UiMetrics.BODY, true, NativeUi.accent(context));
        heading.setPaddingRelative(dp(16), dp(10), dp(16), dp(10));
        heading.setMinHeight(dp(UiMetrics.CONTROL_HEIGHT));
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setAccessibilityHeading(true);
        NativeUi.selectable(heading, 12);
        section.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        Runnable bind = () -> {
            boolean expanded = page.args.getBoolean(key);
            ChromeUiIcon icon = new ChromeUiIcon(context, expanded ? Icon.COLLAPSE : Icon.EXPAND);
            icon.setTint(secondary());
            icon.setBounds(0, 0, dp(20), dp(20));
            heading.setCompoundDrawablesRelative(null, null, icon, null);
            heading.setContentDescription(title + string(context, expanded ? R.string.tap_to_collapse : R.string.tap_to_expand));
            if (expanded && section.getChildCount() == 1) addRows(section, items);
            if (section.getChildCount() > 1) section.getChildAt(1).setVisibility(expanded ? View.VISIBLE : View.GONE);
        };
        bind.run();
        heading.setOnClickListener(v -> {
            boolean expanded = !page.args.getBoolean(key);
            page.args.putBoolean(key, expanded);
            bind.run();
            ListUi.reveal(section.getChildAt(1), expanded);
        });
    }

    private void addRows(LinearLayout parent, List<Item> items) {
        LinearLayout group = new LinearLayout(context);
        group.setOrientation(LinearLayout.VERTICAL);
        int total = items.size();
        for (int i = 0; i < total; i++) {
            View row = buildRow(items.get(i), i, total);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            if (i < total - 1) lp.bottomMargin = dp(2);
            group.addView(row, lp);
        }
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(-1, -2);
        groupLp.bottomMargin = dp(16);
        parent.addView(group, groupLp);
    }

    private void addSectionHeader(String title, int color) {
        TextView heading = label(title, 14, true, color);
        heading.setPaddingRelative(dp(16), dp(6), dp(16), dp(8));
        heading.setAccessibilityHeading(true);
        contents.addView(heading, new LinearLayout.LayoutParams(-1, -2));
    }

    private View buildRow(Item item, int index, int total) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setPaddingRelative(dp(16), dp(12), dp(16), dp(12));
        row.setBackground(NativeUi.groupedItemShape(context, NativeUi.groupSurface(context), index, total));
        row.setClipToOutline(true);
        NativeUi.selectableGrouped(row, index, total);
        row.setOnClickListener(v -> showDetail(item));

        View dot = statusDot(item.health, 8);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.setMarginEnd(dp(12));
        row.addView(dot, dotLp);

        LinearLayout textCol = new LinearLayout(context);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleView = label(item.title, 15, false, primary());
        titleView.setMaxLines(3);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(titleView, new LinearLayout.LayoutParams(-1, -2));

        TextView summaryView = label(item.summary, 12, false,
                item.health == HookStatus.Health.ERROR ? NativeUi.error(context)
                        : item.health == HookStatus.Health.PENDING || item.health == HookStatus.Health.DEGRADED
                        ? NativeUi.warning(context)
                        : secondary());
        summaryView.setMaxLines(2);
        summaryView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(-1, -2);
        sumLp.topMargin = dp(2);
        textCol.addView(summaryView, sumLp);

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, -2, 1);
        colLp.setMarginEnd(dp(10));
        row.addView(textCol, colLp);

        TextView badge = label(item.badge, 11, true, badgeFg(item.health));
        badge.setSingleLine(true);
        badge.setBackground(NativeUi.shape(context, badgeBg(item.health), 6));
        badge.setPaddingRelative(dp(8), dp(3), dp(8), dp(3));
        row.addView(badge, new LinearLayout.LayoutParams(-2, -2));

        return row;
    }

    private void showDetail(Item item) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        Dialog dialog = page.dialog(item.title);
        Context ctx = dialog.getContext();

        LinearLayout box = NativeUi.dialogContainer(ctx);

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = NativeUi.dialogTitle(ctx, item.title, false);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView badge = label(item.badge, 11, true, badgeFg(item.health));
        badge.setBackground(NativeUi.shape(ctx, badgeBg(item.health), 6));
        badge.setPaddingRelative(dp(8), dp(3), dp(8), dp(3));
        top.addView(badge, new LinearLayout.LayoutParams(-2, -2));
        box.addView(top, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = NativeUi.boundedScroll(ctx, 0.48f);
        TextView detail = new TextView(ctx);
        detail.setText(item.details);
        detail.setTextSize(12);
        detail.setTypeface(Typeface.MONOSPACE);
        detail.setTextColor(primary());
        detail.setLineSpacing(0f, 1.35f);
        detail.setTextIsSelectable(true);
        detail.setBackground(NativeUi.shape(ctx, NativeUi.surfaceHighest(ctx), 14));
        detail.setPaddingRelative(dp(12), dp(10), dp(12), dp(10));
        scroll.addView(detail, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, -2, 1);
        scrollLp.topMargin = dp(14);
        box.addView(scroll, scrollLp);

        LinearLayout actions = NativeUi.dialogActions(ctx, false);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(16);

        Button closeBtn = material.compactNeutralButton(ctx);
        closeBtn.setText(string(context, R.string.close));
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        actions.addView(closeBtn, new LinearLayout.LayoutParams(-2, -2));

        Button copyBtn = material.compactPrimaryButton(ctx);
        copyBtn.setText(string(context, R.string.copy_details));
        copyBtn.setOnClickListener(v -> {
            copyText(item.title, item.title + "\n" + item.details, string(context, R.string.details_copied));
            dialog.dismiss();
        });
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(-2, -2);
        actions.addView(copyBtn, copyLp);
        box.addView(actions, actLp);

        NativeUi.presentDialog(activity, dialog, box, NativeUi.DIALOG_WIDE);
    }

    private String adTitle(AdBlockHookStatus.Entry entry) {
        return switch (entry.id()) {
            case "engine" -> string(context, R.string.ad_hook_engine);
            case "connection" -> string(context, R.string.ad_hook_connection);
            case "requests" -> string(context, R.string.ad_hook_requests);
            case "cosmetics" -> string(context, R.string.ad_hook_cosmetics);
            case "scriptlets" -> string(context, R.string.ad_hook_scriptlets);
            default -> entry.title();
        };
    }

    private String diagnostic(String value) {
        return DiagnosticMessages.display(ModuleStrings.forHost(context), value);
    }

    private void copyFullReport() {
        ChromeCompatibility snapshot = refresh(false);
        List<Item> items = new ArrayList<>();
        if (snapshot.bridge() != HookStatus.Health.OFF) items.add(nativeBridgeItem(snapshot.bridge()));
        for (var capability : snapshot.capabilities()) {
            String summary = string(context, capability.summary());
            items.add(new Item(string(context, capability.title()), summary, summary, capability.health(),
                    string(context, badgeFor(capability.health()))));
        }
        for (HookStatus.Entry entry : snapshot.hooks()) {
            boolean off = entry.health == HookStatus.Health.OFF;
            items.add(new Item(string(context, entry.titleResource),
                    off ? string(context, R.string.disabled) : diagnostic(entry.summary()),
                    off ? string(context, R.string.disabled) : diagnostic(entry.details()),
                    entry.health, string(context, badgeFor(entry.health))));
        }
        for (AdBlockHookStatus.Entry entry : snapshot.ads()) {
            items.add(new Item(adTitle(entry), diagnostic(entry.summary()),
                    diagnostic(entry.summary()) + "\n" + diagnostic(entry.details()),
                    entry.health(), string(context, badgeFor(entry.health()))));
        }
        int ok = 0, pending = 0, degraded = 0, errors = 0;
        for (Item item : items) {
            switch (item.health) {
                case OK -> ok++;
                case PENDING -> pending++;
                case DEGRADED -> degraded++;
                case ERROR -> errors++;
                default -> { }
            }
        }
        StringBuilder header = new StringBuilder(string(context, R.string.chromix_hook_status))
                .append(diagnostic(HookStatus.runtime()));
        String chromeVersion = chromeVersionWithCode(activity);
        if (!chromeVersion.isEmpty()) header.append("\nChrome: ").append(chromeVersion);
        header.append("\nAndroid: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(')')
                .append("\nDevice: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append("\nABI: ").append(String.join(", ", Build.SUPPORTED_ABIS))
                .append('\n').append(string(context, snapshot.status().label))
                .append('\n').append(String.format(string(context, R.string.hook_report_summary_format),
                        ok, pending, degraded, errors));
        String report = formatReport(header.toString(), items, string(context, R.string.no_hook_issues_detected));
        copyText(string(context, R.string.hooks), report, string(context, R.string.hook_report_copied));
    }

    static boolean isReportableIssue(HookStatus.Health health) {
        return health == HookStatus.Health.ERROR || health == HookStatus.Health.DEGRADED;
    }

    static String formatReport(String header, List<Item> items, String noIssuesLabel) {
        StringBuilder report = new StringBuilder(header);
        int issues = 0;
        for (Item item : items) {
            if (!isReportableIssue(item.health)) continue;
            issues++;
            report.append("\n\n");
            if (item.badge != null && !item.badge.isEmpty()) report.append('[').append(item.badge).append("] ");
            report.append(item.title).append('\n').append(item.details);
        }
        if (issues == 0 && noIssuesLabel != null && !noIssuesLabel.isEmpty()) {
            report.append("\n\n").append(noIssuesLabel);
        }
        return report.toString();
    }

    private String chromeVersionWithCode(Context host) {
        try {
            PackageInfo info = host.getPackageManager().getPackageInfo(host.getPackageName(), 0);
            if (info.versionName != null && !info.versionName.isEmpty()) {
                return info.versionName + " (" + info.getLongVersionCode() + ")";
            }
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException ignored) { }
        String version = ChromeCompatibility.version(host);
        return version.equals(string(context, R.string.unknown)) ? "" : version;
    }

    private void copyText(String label, String text, String message) {
        NativeUi.copyText(activity, root, label, text, message);
    }

    private Item nativeBridgeItem(HookStatus.Health health) {
        NativeDevToolsBridge.State bridgeState = NativeDevToolsBridge.bridgeState();
        String status = diagnostic(NativeDevToolsBridge.status());
        String summary;
        String badge;
        switch (bridgeState) {
            case ACTIVE -> {
                summary = status;
                badge = string(context, R.string.ok_label);
            }
            case PREPARING -> {
                summary = status;
                badge = string(context, R.string.preparing);
            }
            case DEGRADED -> {
                summary = string(context, R.string.degraded_cdp_only) + status;
                badge = string(context, badgeFor(health));
            }
            default -> {
                summary = status;
                badge = string(context, R.string.awaiting_activation);
            }
        }
        String details = string(context, R.string.status_label) + status
                + "\n" + String.format(string(context, R.string.native_inline_status),
                        diagnostic(NativeDevToolsBridge.restoreStatus()), diagnostic(NativeDevToolsBridge.downloadStatus()),
                        diagnostic(NativeDevToolsBridge.serviceStatus()))
                + string(context, R.string.cross_site_child_frames_oopifs_inherit_preload_scripts);
        return new Item(string(context, R.string.native_devtools_bridge), summary, details, health, badge);
    }

    /** Classifies expected unverified-build / ABI native bridge fallbacks separately from real failures. */
    public static HookStatus.Health nativeBridgeHealth(NativeDevToolsBridge.State bridgeState,
            NativeDevToolsBridge.DegradeReason reason) {
        if (bridgeState == null) return HookStatus.Health.PENDING;
        return switch (bridgeState) {
            case ACTIVE -> HookStatus.Health.OK;
            case PREPARING, UNINITIALIZED -> HookStatus.Health.PENDING;
            case DEGRADED -> reason == NativeDevToolsBridge.DegradeReason.UNVERIFIED_BUILD
                    || reason == NativeDevToolsBridge.DegradeReason.UNSUPPORTED_ABI
                    || reason == NativeDevToolsBridge.DegradeReason.MISSING_ARM64_LIBRARY
                    ? HookStatus.Health.DEGRADED : HookStatus.Health.ERROR;
        };
    }

    /** Determines overall summary status with precedence: errors -> pending -> degraded -> ok -> done. */
    public static HookStatus.Health overallHealth(int ok, int pending, int degraded, int errors) {
        if (errors > 0) return HookStatus.Health.ERROR;
        if (pending > 0) return HookStatus.Health.PENDING;
        if (degraded > 0) return HookStatus.Health.DEGRADED;
        return ok > 0 ? HookStatus.Health.OK : HookStatus.Health.DONE;
    }

    static HealthCounts countHealth(List<Item> items) {
        int ok = 0, pending = 0, degraded = 0, errors = 0, done = 0, inactive = 0;
        for (Item item : items) {
            switch (item.health) {
                case OK -> ok++;
                case PENDING -> pending++;
                case DEGRADED -> degraded++;
                case ERROR -> errors++;
                case DONE -> done++;
                case OFF, NO_RULES -> inactive++;
            }
        }
        return new HealthCounts(ok, pending, degraded, errors, done, inactive);
    }

    public static String bucket(HookStatus.Entry entry) {
        return switch (entry.group) {
            case STARTUP -> "init";
            case PAGE, INSTALL -> "core";
            case NTP, MENU, PAGE_INFO, OMNIBOX, BOTTOM_BAR, DOWNLOAD -> "chrome";
            case SETTINGS, SYSTEM -> "settings";
        };
    }

    public static int badgeFor(HookStatus.Health health) {
        return switch (health) {
            case OK -> R.string.ok_label;
            case PENDING -> R.string.pending_label_text;
            case DEGRADED -> R.string.degraded;
            case ERROR -> R.string.error;
            case DONE -> R.string.finished_label;
            case OFF -> R.string.off;
            case NO_RULES -> R.string.disabled;
        };
    }

    private View statusDot(HookStatus.Health health, int sizeDp) {
        View dot = new View(context);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(healthAccent(health));
        circle.setSize(dp(sizeDp), dp(sizeDp));
        dot.setBackground(circle);
        return dot;
    }

    private int headlineColor(HookStatus.Health health) {
        return switch (health) {
            case DONE, OFF, NO_RULES -> primary();
            default -> healthAccent(health);
        };
    }

    private int healthAccent(HookStatus.Health health) {
        return switch (health) {
            case OK -> NativeUi.success(context);
            case PENDING, DEGRADED -> NativeUi.warning(context);
            case ERROR -> NativeUi.error(context);
            case DONE, OFF, NO_RULES -> NativeUi.outlineVariant(context);
        };
    }

    private int badgeFg(HookStatus.Health health) {
        return switch (health) {
            case OK -> NativeUi.success(context);
            case PENDING, DEGRADED -> NativeUi.warning(context);
            case ERROR -> NativeUi.onErrorContainer(context);
            case DONE, OFF, NO_RULES -> secondary();
        };
    }

    private int badgeBg(HookStatus.Health health) {
        return switch (health) {
            case OK -> NativeUi.successContainer(context);
            case PENDING, DEGRADED -> NativeUi.warningContainer(context);
            case ERROR -> NativeUi.errorContainer(context);
            case DONE, OFF, NO_RULES -> NativeUi.surfaceHighest(context);
        };
    }

    private TextView label(String text, int sizeSp, boolean medium, int color) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        if (medium) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private int primary() { return NativeUi.color(context, android.R.attr.textColorPrimary); }
    private int secondary() { return NativeUi.color(context, android.R.attr.textColorSecondary); }
    private int dp(int value) { return NativeUi.dp(context, value); }
}
