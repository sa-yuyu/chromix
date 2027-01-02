package io.github.chromix;



import io.github.chromix.ui.AboutPage;
import io.github.chromix.ui.ModuleSettingsLaunch;
import io.github.chromix.ui.NativeUi;
import io.github.chromix.core.ChromixPolicy;
import android.app.Activity;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.libxposed.service.HookedTarget;
import io.github.libxposed.service.XposedService;

public final class MainActivity extends Activity {
    enum HeroAction { NONE, REQUEST_SCOPE, OPEN_CHROME }

    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private final Runnable refresh = this::refresh;
    private int generation;
    private HomeApplication app;
    private LinearLayout statusCard;
    private StatusBadgeView statusBadge;
    private TextView status, statusDetail;
    private Button openChromeBtn;
    private TextView chromeValue, chromeSub, frameworkValue, frameworkSub;
    private CompoundButton hideIconToggle;
    private boolean bindingHideIcon;
    private HeroAction heroAction = HeroAction.NONE;
    private Dialog browserPickerDialog;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        app = (HomeApplication) getApplication();

        int bg = getColor(R.color.home_background);
        int panel = getColor(R.color.home_panel);
        int accent = getColor(R.color.home_accent);
        int textPrimary = NativeUi.color(this, android.R.attr.textColorPrimary);
        int textSecondary = NativeUi.color(this, android.R.attr.textColorSecondary);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(bg);
        scroll.setFillViewport(true);
        NativeUi.applySystemBarInsets(scroll);
        LinearLayout page = NativeUi.maxWidthColumn(this, 600);
        page.setPadding(dp(20), dp(24), dp(20), dp(32));
        FrameLayout.LayoutParams pageLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pageLp.gravity = Gravity.CENTER_HORIZONTAL;
        scroll.addView(page, pageLp);

        LinearLayout titleBar = new LinearLayout(this);
        titleBar.setOrientation(LinearLayout.HORIZONTAL);
        titleBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams titleBarLp = matchWrap();
        titleBarLp.setMarginStart(dp(2));
        page.addView(titleBar, titleBarLp);

        ImageView brandIcon = AboutPage.appIconView(this, 34);
        LinearLayout.LayoutParams brandIconLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        brandIconLp.setMarginEnd(dp(12));
        titleBar.addView(brandIcon, brandIconLp);

        TextView heading = text("chromix", 28, false);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setAccessibilityHeading(true);
        titleBar.addView(heading, matchWrap());

        // 1. Status hero card with circular vector status badge + explicit Filled CTA button.
        statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setPadding(dp(18), dp(20), dp(18), dp(18));
        statusCard.setBackground(AboutPage.heroCardBackground(this, panel, accent, NativeUi.dark(this), 24));
        statusCard.setClipToOutline(true);
        page.addView(statusCard, below(20));

        LinearLayout heroTop = new LinearLayout(this);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);
        statusCard.addView(heroTop, matchWrap());

        statusBadge = new StatusBadgeView(this);
        statusBadge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(dp(46), dp(46));
        badgeLp.setMarginEnd(dp(16));
        heroTop.addView(statusBadge, badgeLp);

        LinearLayout summary = column();
        heroTop.addView(summary, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        status = text(getString(R.string.checking), 19, false);
        status.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        status.setTextColor(getColor(R.color.home_on_status));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        summary.addView(status, matchWrap());

        statusDetail = text(getString(R.string.connecting_to_xposed), 13.5f, false);
        statusDetail.setTextColor(getColor(R.color.home_on_status));
        statusDetail.setAlpha(0.86f);
        summary.addView(statusDetail, below(3));

        NativeUi nativeUi = new NativeUi();
        openChromeBtn = nativeUi.button(this, true);
        openChromeBtn.setText(getString(R.string.open_chrome));
        openChromeBtn.setVisibility(View.GONE);
        openChromeBtn.setOnClickListener(v -> performHeroAction());
        statusCard.addView(openChromeBtn, below(16));

        // 2. Environment 2x2 Bento grid
        page.addView(sectionHeader(getString(R.string.runtime_environment), accent), sectionParams());

        LinearLayout row1 = horizontalRow();
        String channel = BuildConfig.DEBUG ? getString(R.string.debug_label) : getString(R.string.release);
        row1.addView(bentoTile(panel, getString(R.string.module), BuildConfig.VERSION_NAME, channel + " · " + BuildConfig.VERSION_CODE),
                bentoParams(true));
        TileRefs chromeTile = bentoTileRefs(panel, "Chrome", getString(R.string.loading), "");
        chromeValue = chromeTile.value;
        chromeSub = chromeTile.sub;
        row1.addView(chromeTile.card, bentoParams(false));
        page.addView(row1, matchWrap());

        LinearLayout row2 = horizontalRow();
        TileRefs xposedTile = bentoTileRefs(panel, "Xposed", "—", "API —");
        frameworkValue = xposedTile.value;
        frameworkSub = xposedTile.sub;
        row2.addView(xposedTile.card, bentoParams(true));
        row2.addView(bentoTile(panel, "Android", "Android " + Build.VERSION.RELEASE, "API " + Build.VERSION.SDK_INT),
                bentoParams(false));
        page.addView(row2, below(10));

        // 3. Grouped settings card aligned with AboutPage styling
        page.addView(sectionHeader(getString(R.string.settings), accent), sectionParams());

        LinearLayout settings = column();
        settings.setBackground(NativeUi.shape(this, panel, 20));
        settings.setClipToOutline(true);
        page.addView(settings, matchWrap());

        hideIconToggle = nativeUi.toggle(this);
        hideIconToggle.setOnCheckedChangeListener((button, checked) -> {
            if (bindingHideIcon) return;
            boolean actual = setLauncherHidden(checked);
            if (actual != checked) {
                bindingHideIcon = true;
                try { hideIconToggle.setChecked(actual); } finally { bindingHideIcon = false; }
            }
            NativeUi.snackbar(scroll, actual ? getString(R.string.launcher_icon_hidden) : getString(R.string.launcher_icon_visible), null, null);
        });
        syncHideIconToggle();

        int dividerColor = NativeUi.divider(this);
        settings.addView(AboutPage.toggleRow(this, AboutPage.GLYPH_EYE_OFF,
                getString(R.string.hide_launcher_icon), getString(R.string.hide_launcher_icon_summary),
                textPrimary, textSecondary, hideIconToggle), matchWrap());
        AboutPage.addDivider(settings, this, dividerColor);
        settings.addView(AboutPage.actionRow(this, AboutPage.GLYPH_SETTINGS,
                getString(R.string.open_module_settings), "",
                textPrimary, textSecondary, AboutPage.chevronView(this, textSecondary),
                this::openModuleSettings), matchWrap());
        AboutPage.addDivider(settings, this, dividerColor);
        settings.addView(AboutPage.actionRow(this, AboutPage.GLYPH_INFO,
                getString(R.string.about_chromix), "",
                textPrimary, textSecondary, AboutPage.chevronView(this, textSecondary),
                () -> startActivity(new Intent(this, AboutActivity.class))), matchWrap());

        applyStatusTone(2);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        syncHideIconToggle();
        app.onFrameworkChanged = refresh;
        refresh();
    }

    @Override protected void onPause() {
        if (app.onFrameworkChanged == refresh) app.onFrameworkChanged = null;
        status.removeCallbacks(refresh);
        generation++;
        super.onPause();
    }

    @Override protected void onDestroy() {
        dismissBrowserPicker();
        reader.shutdownNow();
        super.onDestroy();
    }

    private void dismissBrowserPicker() {
        if (browserPickerDialog != null && browserPickerDialog.isShowing()) browserPickerDialog.dismiss();
        browserPickerDialog = null;
    }

    private record BrowserTarget(String packageName, String label, String version, Boolean scoped) { }

    private void openModuleSettings() {
        XposedService service = app.framework;
        reader.execute(() -> {
            List<String> scope = null;
            if (service != null) {
                try { scope = service.getScope(); } catch (RuntimeException ignored) { }
            }
            PackageManager pm = getPackageManager();
            List<BrowserTarget> installed = new ArrayList<>();
            for (String browser : ChromixPolicy.BROWSERS) {
                if (pm.getLaunchIntentForPackage(browser) == null) continue;
                try {
                    PackageInfo info = pm.getPackageInfo(browser, 0);
                    String label = info.applicationInfo == null
                            ? browser : String.valueOf(pm.getApplicationLabel(info.applicationInfo));
                    String version = info.versionName == null ? "" : info.versionName;
                    Boolean scoped = scope == null ? null : scope.contains(browser);
                    installed.add(new BrowserTarget(browser, label, version, scoped));
                } catch (PackageManager.NameNotFoundException ignored) { }
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (installed.isEmpty()) {
                    NativeUi.snackbar(status, getString(R.string.no_supported_browser_installed), null, null);
                } else if (installed.size() == 1) {
                    launchBrowserModuleSettings(installed.get(0).packageName());
                } else {
                    showBrowserPicker(installed);
                }
            });
        });
    }

    private void showBrowserPicker(List<BrowserTarget> targets) {
        dismissBrowserPicker();
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle(getString(R.string.choose_browser));
        LinearLayout layout = NativeUi.dialogContainer(this);
        layout.addView(NativeUi.dialogTitle(this, getString(R.string.choose_browser), false), matchWrap());

        int textPrimary = NativeUi.color(this, android.R.attr.textColorPrimary);
        int textSecondary = NativeUi.color(this, android.R.attr.textColorSecondary);

        ScrollView scroll = new ScrollView(this) {
            @Override protected void onMeasure(int width, int height) {
                int limit = Math.round(getResources().getDisplayMetrics().heightPixels * 0.56f);
                if (MeasureSpec.getMode(height) != MeasureSpec.UNSPECIFIED) {
                    limit = Math.min(limit, MeasureSpec.getSize(height));
                }
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
            }
        };
        LinearLayout list = column();
        for (int i = 0; i < targets.size(); i++) {
            BrowserTarget target = targets.get(i);
            StringBuilder summary = new StringBuilder();
            if (!target.version().isEmpty()) summary.append(target.version());
            if (target.scoped() != null) {
                if (summary.length() > 0) summary.append(" · ");
                summary.append(getString(target.scoped() ? R.string.scope_enabled_short : R.string.scope_disabled_short));
            }
            LinearLayout row = column();
            row.setPadding(dp(16), dp(12), dp(16), dp(12));
            row.setMinimumHeight(dp(48));
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(NativeUi.groupedItemShape(this, NativeUi.groupSurface(this), i, targets.size()));
            row.setClipToOutline(true);
            NativeUi.selectableGrouped(row, i, targets.size());
            TextView titleView = text(target.label(), 15, false);
            titleView.setTextColor(textPrimary);
            titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            row.addView(titleView, matchWrap());
            if (summary.length() > 0) {
                TextView subView = text(summary.toString(), 13, false);
                subView.setTextColor(textSecondary);
                row.addView(subView, below(2));
            }
            row.setOnClickListener(v -> {
                dismissBrowserPicker();
                launchBrowserModuleSettings(target.packageName());
            });
            LinearLayout.LayoutParams rowLp = matchWrap();
            if (i > 0) rowLp.topMargin = dp(2);
            list.addView(row, rowLp);
        }
        scroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        scrollLp.topMargin = dp(14);
        layout.addView(scroll, scrollLp);

        LinearLayout actions = NativeUi.dialogActions(this, false);
        Button cancel = new NativeUi().tonalButton(this);
        cancel.setText(getString(R.string.cancel));
        cancel.setOnClickListener(v -> dismissBrowserPicker());
        actions.addView(cancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        layout.addView(actions, below(18));

        dialog.setOnDismissListener(ignored -> {
            if (browserPickerDialog == dialog) browserPickerDialog = null;
        });
        if (NativeUi.presentDialog(this, dialog, layout, NativeUi.DIALOG_COMPACT)) {
            browserPickerDialog = dialog;
        }
    }

    private void launchBrowserModuleSettings(String packageName) {
        Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch == null) {
            NativeUi.snackbar(status, getString(R.string.chrome_launcher_unavailable), null, null);
            return;
        }
        ModuleSettingsLaunch.prepareIntent(this, launch, ModuleSettingsLaunch.DEFAULT_ROUTE);
        try {
            startActivity(launch);
        } catch (RuntimeException failure) {
            NativeUi.snackbar(status, getString(R.string.could_not_open_chrome), null, null);
        }
    }

    private void refresh() {
        status.removeCallbacks(refresh);
        int request = ++generation;
        XposedService service = app.framework;
        reader.execute(() -> {
            String browser;
            boolean chromeInstalled;
            try {
                browser = getPackageManager().getPackageInfo(ChromixPolicy.PACKAGE, 0).versionName;
                chromeInstalled = true;
            } catch (PackageManager.NameNotFoundException e) {
                browser = getString(R.string.not_installed);
                chromeInstalled = false;
            }
            String name = getString(R.string.disconnected_label), level = "API —";
            String headline = getString(R.string.module_inactive);
            String detail = getString(R.string.activate_the_module_and_select_chrome_in_lsposed);
            int tone = 0; // 0 = inactive (red), 1 = warning (amber), 2 = active & ready (green/accent)
            HeroAction nextAction = HeroAction.NONE;
            long bindGraceRemainingMs = 0L;
            if (service != null) {
                try {
                    name = service.getFrameworkName() + " " + service.getFrameworkVersion();
                    level = "API " + service.getApiVersion();
                    headline = getString(R.string.module_active);
                    ChromeStatus chromeStatus = chromeStatus(service);
                    detail = chromeStatus.detail;
                    tone = chromeStatus.tone;
                    nextAction = resolveHeroAction(true, chromeInstalled, chromeStatus.hasScope);
                } catch (RuntimeException unavailable) {
                    headline = getString(R.string.module_error);
                    detail = getString(R.string.xposed_service_unavailable);
                    tone = 1;
                    nextAction = HeroAction.NONE;
                }
            } else if (!app.everBound) {
                long elapsed = android.os.SystemClock.elapsedRealtime() - app.startedAt;
                if (elapsed < 800L) {
                    bindGraceRemainingMs = Math.max(100L, 800L - elapsed);
                    name = getString(R.string.checking_label);
                    headline = getString(R.string.checking);
                    detail = getString(R.string.connecting_to_xposed);
                    tone = 2;
                    nextAction = HeroAction.NONE;
                }
            }
            String version = browser, chromeHint = chromeInstalled ? "" : getString(R.string.install_chrome_first);
            String frameworkName = name, apiLabel = level;
            String currentHeadline = headline, currentDetail = detail;
            int currentTone = tone;
            long nextDelayMs = bindGraceRemainingMs > 0L ? bindGraceRemainingMs : (service != null ? 5000L : 2000L);
            HeroAction finalAction = nextAction;
            runOnUiThread(() -> {
                if (generation != request) return;
                chromeValue.setText(version);
                chromeSub.setText(chromeHint);
                chromeSub.setVisibility(chromeHint.isEmpty() ? View.GONE : View.VISIBLE);
                frameworkValue.setText(frameworkName);
                frameworkSub.setText(apiLabel);
                if (!currentHeadline.contentEquals(status.getText())) status.setText(currentHeadline);
                if (!currentDetail.contentEquals(statusDetail.getText())) statusDetail.setText(currentDetail);
                heroAction = finalAction;
                updateHeroButton(finalAction);
                applyStatusTone(currentTone);
                status.postDelayed(refresh, nextDelayMs);
            });
        });
    }

    static HeroAction resolveHeroAction(boolean serviceBound, boolean chromeInstalled, boolean hasScope) {
        if (!serviceBound || !chromeInstalled) return HeroAction.NONE;
        return hasScope ? HeroAction.OPEN_CHROME : HeroAction.REQUEST_SCOPE;
    }

    private void updateHeroButton(HeroAction action) {
        switch (action) {
            case REQUEST_SCOPE -> {
                openChromeBtn.setText(getString(R.string.grant_chrome_scope));
                openChromeBtn.setVisibility(View.VISIBLE);
            }
            case OPEN_CHROME -> {
                openChromeBtn.setText(getString(R.string.open_chrome));
                openChromeBtn.setVisibility(View.VISIBLE);
            }
            case NONE -> openChromeBtn.setVisibility(View.GONE);
        }
    }

    private void performHeroAction() {
        switch (heroAction) {
            case OPEN_CHROME -> openChrome();
            case REQUEST_SCOPE -> {
                XposedService service = app.framework;
                if (service == null || !requestChromeScope(service)) {
                    NativeUi.snackbar(openChromeBtn,
                            getString(R.string.select_chrome_for_chromix_in_lsposed_manager), null, null);
                }
            }
            case NONE -> { }
        }
    }

    private boolean requestChromeScope(XposedService service) {
        try {
            service.requestScope(ChromixPolicy.BROWSERS,
                    new XposedService.OnScopeEventListener() {
                        @Override public void onScopeRequestApproved(List<String> approved) {
                            runOnUiThread(() -> {
                                NativeUi.snackbar(openChromeBtn, getString(R.string.chrome_scope_granted), null, null);
                                refresh();
                            });
                        }

                        @Override public void onScopeRequestFailed(String message) {
                            runOnUiThread(() -> {
                                String hint = message == null || message.isEmpty()
                                        ? getString(R.string.select_chrome_for_chromix_in_lsposed_manager)
                                        : getString(R.string.scope_request_failed) + message + getString(R.string.select_chrome_manually_in_lsposed);
                                NativeUi.snackbar(openChromeBtn, hint, null, null);
                            });
                        }
                    });
            NativeUi.snackbar(openChromeBtn, getString(R.string.requested_chrome_scope_in_lsposed), null, null);
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private void openChrome() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(ChromixPolicy.PACKAGE);
        if (launch == null) {
            NativeUi.snackbar(openChromeBtn, getString(R.string.chrome_launcher_unavailable), null, null);
            return;
        }
        try {
            startActivity(launch);
        } catch (RuntimeException failure) {
            NativeUi.snackbar(openChromeBtn, getString(R.string.could_not_open_chrome), null, null);
        }
    }

    private void applyStatusTone(int tone) {
        boolean dark = NativeUi.dark(this);
        int panel = getColor(R.color.home_panel);
        int fg, badgeBg;
        if (tone == 2) {
            int accent = getColor(R.color.home_accent);
            fg = getColor(R.color.home_on_status);
            badgeBg = blendAlpha(accent, dark ? 0x33 : 0x26);
            statusCard.setBackground(AboutPage.heroCardBackground(this, panel, accent, dark, 24));
        } else if (tone == 1) {
            int warn = NativeUi.warning(this);
            fg = warn;
            badgeBg = blendAlpha(fg, dark ? 0x2B : 0x24);
            statusCard.setBackground(AboutPage.heroCardBackground(this, panel, warn, dark, 24));
        } else {
            int err = NativeUi.error(this);
            fg = NativeUi.onErrorContainer(this);
            badgeBg = blendAlpha(fg, dark ? 0x2B : 0x22);
            statusCard.setBackground(AboutPage.heroCardBackground(this, panel, err, dark, 24));
        }
        status.setTextColor(fg);
        statusDetail.setTextColor(fg);
        statusBadge.update(tone, badgeBg, fg);
    }

    private static int blendAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    private record ChromeStatus(String detail, int tone, boolean hasScope) { }

    private ChromeStatus chromeStatus(XposedService service) {
        for (HookedTarget target : service.getRunningTargets()) {
            if (!ChromixPolicy.PACKAGE.equals(target.getProcessName())) continue;
            return switch (target.getState()) {
                case UP_TO_DATE -> new ChromeStatus(getString(R.string.chrome_loaded_engine_and_bridge_ready), 2, true);
                case STALE -> new ChromeStatus(getString(R.string.restart_chrome_to_load_the_updated_module), 1, true);
                case RELOADING -> new ChromeStatus(getString(R.string.chrome_is_reloading_the_module), 1, true);
                case FAILED -> new ChromeStatus(getString(R.string.module_reload_failed_restart_chrome), 1, true);
            };
        }
        return service.getScope().contains(ChromixPolicy.PACKAGE)
                ? new ChromeStatus(getString(R.string.chrome_scope_granted_engine_ready), 2, true)
                : new ChromeStatus(getString(R.string.enable_the_chrome_scope_in_lsposed), 1, false);
    }

    private record TileRefs(LinearLayout card, TextView value, TextView sub) { }

    private LinearLayout bentoTile(int panelColor, String label, String value, String sub) {
        return bentoTileRefs(panelColor, label, value, sub).card;
    }

    private TileRefs bentoTileRefs(int panelColor, String label, String value, String sub) {
        LinearLayout card = column();
        card.setBackground(NativeUi.shape(this, panelColor, 20));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setMinimumHeight(dp(92));

        TextView labelView = text(label, 12, true);
        card.addView(labelView, matchWrap());

        TextView valueView = text(value, 15.5f, false);
        valueView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        valueView.setMaxLines(2);
        valueView.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(valueView, below(8));

        TextView subView = text(sub, 12, true);
        subView.setMaxLines(2);
        subView.setEllipsize(TextUtils.TruncateAt.END);
        subView.setVisibility(sub == null || sub.isEmpty() ? View.GONE : View.VISIBLE);
        card.addView(subView, below(2));

        return new TileRefs(card, valueView, subView);
    }

    private LinearLayout horizontalRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        return row;
    }

    private LinearLayout.LayoutParams bentoParams(boolean left) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        if (left) lp.setMarginEnd(dp(5));
        else lp.setMarginStart(dp(5));
        return lp;
    }

    private TextView sectionHeader(String title, int accent) {
        TextView view = new TextView(this);
        view.setText(title);
        view.setTextSize(14);
        view.setTextColor(accent);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setAccessibilityHeading(true);
        return view;
    }

    private LinearLayout.LayoutParams sectionParams() {
        LinearLayout.LayoutParams lp = matchWrap();
        lp.topMargin = dp(24);
        lp.bottomMargin = dp(10);
        lp.setMarginStart(dp(12));
        return lp;
    }

    private TextView text(String value, float size, boolean secondary) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(NativeUi.color(this, secondary ? android.R.attr.textColorSecondary : android.R.attr.textColorPrimary));
        return view;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams below(int space) {
        LinearLayout.LayoutParams params = matchWrap();
        params.topMargin = dp(space);
        return params;
    }

    private int dp(int size) { return NativeUi.dp(this, size); }

    private ComponentName launcherAlias() {
        return new ComponentName(this, MainActivity.class.getPackage().getName() + ".LauncherAlias");
    }

    private boolean isLauncherHidden() {
        return getPackageManager().getComponentEnabledSetting(launcherAlias())
                == PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
    }

    private boolean setLauncherHidden(boolean hide) {
        int next = hide ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                : PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        getPackageManager().setComponentEnabledSetting(launcherAlias(), next, PackageManager.DONT_KILL_APP);
        return isLauncherHidden();
    }

    private void syncHideIconToggle() {
        if (hideIconToggle == null) return;
        bindingHideIcon = true;
        try { hideIconToggle.setChecked(isLauncherHidden()); }
        finally { bindingHideIcon = false; }
    }

    /** Circular Material status badge: checkmark (ok), exclamation (warn), cross (inactive). */
    private static final class StatusBadgeView extends View {
        private int tone = 2;
        private final Paint circlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        StatusBadgeView(Context context) {
            super(context);
            circlePaint.setStyle(Paint.Style.FILL);
            glyphPaint.setStyle(Paint.Style.STROKE);
            glyphPaint.setStrokeCap(Paint.Cap.ROUND);
            glyphPaint.setStrokeJoin(Paint.Join.ROUND);
            dotPaint.setStyle(Paint.Style.FILL);
        }

        void update(int tone, int bgColor, int fgColor) {
            this.tone = tone;
            circlePaint.setColor(bgColor);
            glyphPaint.setColor(fgColor);
            dotPaint.setColor(fgColor);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float s = Math.min(w, h);
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            canvas.drawCircle(cx, cy, s * 0.48f, circlePaint);

            glyphPaint.setStrokeWidth(s * 0.068f);
            path.reset();
            if (tone == 2) {
                // Checkmark
                path.moveTo(w * 0.30f, h * 0.51f);
                path.lineTo(w * 0.44f, h * 0.65f);
                path.lineTo(w * 0.71f, h * 0.37f);
                canvas.drawPath(path, glyphPaint);
            } else if (tone == 1) {
                // Exclamation mark
                path.moveTo(cx, h * 0.30f);
                path.lineTo(cx, h * 0.55f);
                canvas.drawPath(path, glyphPaint);
                canvas.drawCircle(cx, h * 0.68f, s * 0.042f, dotPaint);
            } else {
                // Cross
                path.moveTo(w * 0.35f, h * 0.35f);
                path.lineTo(w * 0.65f, h * 0.65f);
                path.moveTo(w * 0.65f, h * 0.35f);
                path.lineTo(w * 0.35f, h * 0.65f);
                canvas.drawPath(path, glyphPaint);
            }
        }
    }
}
