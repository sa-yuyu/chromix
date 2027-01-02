// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.script.ChromeFlag;
import io.github.chromix.core.RemoteUrls;
import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;






import io.github.chromix.script.ScriptStore;
import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.HostReflection;
import io.github.chromix.core.ChromixPolicy;
import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.lang.reflect.Proxy;

/** Reuses Chrome's native PageInfoRowView and PageInfo subpage container for Userscript & AdBlock entries. */
public final class ChromePageInfoHooks {
    private static final String TAG_SCRIPTS = "chromix_page_info_scripts";
    private static final String TAG_ADBLOCK = "chromix_page_info_adblock";
    private static final String ROW_CLASS = "org.chromium.components.page_info.PageInfoRowView";
    private static final String SECURITY_VIEW_CLASS = "org.chromium.components.page_info.ConnectionSecurityView";
    private static volatile boolean active;
    private static volatile Method launchMethod;
    private static volatile Method removedMethod;

    public enum Tone { ACCENT, SUCCESS, WARNING, MUTED }
    public record RowSummary(String badge, String detail, Tone tone) {
        public String subtitle() {
            if (badge.isEmpty()) return detail;
            return detail.isEmpty() ? badge : badge + " · " + detail;
        }
    }

    private ChromePageInfoHooks() { }

    static boolean isActive() { return active; }

    // Chrome caches the initial placement in StatusMediator. Keep the
    // decision stable until restart, including menu, padding and accessibility.
    static void installPlacement(NativeScriptUi ui) {
        String id = "site_controls";
        if (HookStatus.isInstalled(id)) return;
        try {
            if (!ui.store.chrome(ChromeFlag.KEEP_SITE_CONTROLS)) {
                HookStatus.disabled(id);
                return;
            }
            Method placement = ChromeHostResolver.require("page_info_in_menu");
            Method update = ChromeHostResolver.require("status_med_update");
            Field secureIcon = ChromeHostResolver.requireField("page_info_secure_icon");
            HookInstaller.sharedGroup(Map.of(
                    placement, new HookInstaller.Callback(id) {
                        @Override protected void beforeCall(HookInstaller.Call call) {
                            call.setResult(false);
                        }
                    },
                    update, new HookInstaller.Callback(id) {
                        @Override protected void beforeCall(HookInstaller.Call call) throws IllegalAccessException {
                            // The mediator may have cached the original flag before DEX discovery.
                            if (!secureIcon.getBoolean(call.thisObject)) secureIcon.setBoolean(call.thisObject, true);
                        }
                    }), update);
            Activity owner = ChromeUiHooks.lastResumedActivity();
            if (owner != null && ui.alive(owner) && ChromeHostResolver.has("address_status_coordinator")
                    && ChromeHostResolver.has("address_status_mediator")) {
                View bar = owner.findViewById(ChromeBottomBarHooks.hostId(owner, "location_bar"));
                Field coordinator = ChromeHostResolver.requireField("address_status_coordinator");
                if (!coordinator.getDeclaringClass().isInstance(bar)) return;
                Object current = coordinator.get(bar);
                Object status = current == null ? null : ChromeHostResolver.get("address_status_mediator", current);
                if (status != null && !secureIcon.getBoolean(status)) update.invoke(status, 0);
            }
        } catch (Throwable failure) {
            HookStatus.failed(id, failure);
        }
    }

    static void install(NativeScriptUi ui) {
        if (!ChromeCompatibility.enabled("page_info", HookStatus.Group.PAGE_INFO, false, false, ui.store::chrome)) {
            active = false;
            HookInstaller.disable("page_info");
            return;
        }
        if (active) return;
        launchMethod = null;
        removedMethod = null;
        for (String key : new String[]{"page_info_update", "page_info_dismiss"}) ChromeHostResolver.require(key);
        for (String key : new String[]{"page_info_view", "page_info_row", "page_info_contents",
                "page_info_row_icon", "page_info_row_title", "page_info_row_subtitle"}) {
            ChromeHostResolver.requireField(key);
        }
        try {
            launchMethod = ChromeHostResolver.require("page_info_launch");
            removedMethod = ChromeHostResolver.require("page_info_subpage_removed");
        } catch (Throwable unavailable) {
            launchMethod = null;
            removedMethod = null;
        }
        HookInstaller.optionalMethod(ChromeHostResolver.require("page_info_update"), new HookInstaller.Callback("page_info") {
            @Override protected void afterCall(HookInstaller.Call hook) {
                if (hook.hasThrowable() || hook.thisObject == null) return;
                try {
                    attach(hook.thisObject, ui);
                } catch (Throwable failure) {
                    HookInstaller.error(failure);
                    Log.w(ChromixPolicy.LOG_TAG, "PAGE_INFO_ATTACH_FAILED: " + failure.getClass().getSimpleName());
                }
            }
        });
        active = true;
        Log.i(ChromixPolicy.LOG_TAG, "US_PAGE_INFO_HOOK_READY subpage=" + (launchMethod != null));
    }

    private static void attach(Object controller, NativeScriptUi ui) {
        Object pageInfoViewObj = ChromeHostResolver.get("page_info_view", controller);
        if (!(pageInfoViewObj instanceof View pageInfoView)) return;
        Object anchorRow = ChromeHostResolver.get("page_info_row", pageInfoViewObj);
        if (!(anchorRow instanceof View rowView)) return;
        ViewGroup parent = resolveRowContainer(pageInfoView, rowView);
        if (parent == null) return;

        if (ui.store.chrome(ChromeFlag.HIDE_SITE_ABOUT)) hideRow(parent, rowView, "page_info_about_id");
        if (ui.store.chrome(ChromeFlag.HIDE_SITE_HISTORY)) hideRow(parent, rowView, "page_info_history_id");

        View existingScripts = parent.findViewWithTag(TAG_SCRIPTS);
        View existingAdblock = parent.findViewWithTag(TAG_ADBLOCK);
        if (!ui.store.chrome(ChromeFlag.PAGE_INFO_ENTRY)) {
            if (existingScripts != null) parent.removeView(existingScripts);
            if (existingAdblock != null) parent.removeView(existingAdblock);
            return;
        }

        Object contents = ChromeHostResolver.get("page_info_contents", controller);
        Activity activity = resolveActivity(contents, rowView.getContext());
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        String url = "";
        boolean privateTab = false;
        Object tab = ui.activeTab(activity);
        if (tab != null) {
            Object tabContents = HostReflection.callMethod(tab, "getWebContents");
            if (contents == null || tabContents == contents) {
                url = ChromeHost.urlSpec(HostReflection.callMethod(tab, "getUrl"));
                privateTab = Boolean.TRUE.equals(HostReflection.callMethod(tab, "isIncognito"));
            }
        }
        if (url.isEmpty() && contents != null) {
            try { url = ChromeHost.urlSpec(HostReflection.callMethod(contents, "getLastCommittedUrl")); }
            catch (Throwable ignored) { }
        }
        String site = RemoteUrls.site(url);

        RowSummary scriptRow = computeScriptSummary(ModuleStrings.forHost(activity)::getString, ui.store, url, site, privateTab);
        RowSummary adblockRow = computeAdblockSummary(ModuleStrings.forHost(activity), ui.adblock, contents, url, site, privateTab);

        Class<?> rowClass = rowView.getClass();
        Context themed = privateTab ? NativeUi.incognitoSettingsContext(activity) : NativeUi.settingsContext(activity);
        int insertIndex = insertPosition(parent);

        View scriptsView = existingScripts != null ? existingScripts : createNativeRow(rowClass, parent, TAG_SCRIPTS);
        bindNativeRow(scriptsView, themed, string(activity, R.string.userscripts), scriptRow, false,
                () -> openEntry(activity, controller, pageInfoView, ui, false));
        if (scriptsView.getParent() == null) {
            parent.addView(scriptsView, insertIndex++);
        }

        View adblockView = existingAdblock != null ? existingAdblock : createNativeRow(rowClass, parent, TAG_ADBLOCK);
        bindNativeRow(adblockView, themed, string(activity, R.string.adblock), adblockRow, true,
                () -> openEntry(activity, controller, pageInfoView, ui, true));
        trimBottomRowPadding(pageInfoView, adblockView, themed);
        if (adblockView.getParent() == null) {
            parent.addView(adblockView, insertIndex);
        }
    }

    /** Chrome's FadingEdgeScrollView already adds 16dp bottom padding; trim the last row's bottom inset to avoid double whitespace. */
    private static void trimBottomRowPadding(View pageInfoView, View lastRow, Context themed) {
        boolean scrollHasBottomPad = false;
        android.view.ViewParent p = pageInfoView.getParent();
        for (int depth = 0; depth < 6 && p instanceof View v; depth++, p = v.getParent()) {
            if (v instanceof android.widget.ScrollView && v.getPaddingBottom() >= NativeUi.dp(themed, 12)) {
                scrollHasBottomPad = true;
                break;
            }
        }
        if (lastRow instanceof ViewGroup vg && vg.getChildCount() > 0) {
            View inner = vg.getChildAt(0);
            int targetBottom = NativeUi.dp(themed, scrollHasBottomPad ? 4 : 12);
            if (inner.getPaddingBottom() != targetBottom) {
                inner.setPaddingRelative(inner.getPaddingStart(), inner.getPaddingTop(),
                        inner.getPaddingEnd(), targetBottom);
            }
        }
    }

    private static View createNativeRow(Class<?> rowClass, ViewGroup parent, String tag) {
        View row = (View) HostReflection.newInstance(
                rowClass, new Class<?>[]{Context.class, AttributeSet.class}, parent.getContext(), null);
        row.setTag(tag);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private static void bindNativeRow(View row, Context themed, String title, RowSummary info,
                                      boolean adblock, Runnable action) {
        ImageView iconView = (ImageView) ChromeHostResolver.get("page_info_row_icon", row);
        TextView titleView = (TextView) ChromeHostResolver.get("page_info_row_title", row);
        TextView subtitleView = (TextView) ChromeHostResolver.get("page_info_row_subtitle", row);

        row.setVisibility(View.VISIBLE);
        Drawable icon = ChromeUiIcon.menu(themed, adblock);
        iconView.setImageDrawable(icon);
        iconView.setImageTintList(ColorStateList.valueOf(iconTint(themed, info.tone)));

        titleView.setText(title);
        titleView.setVisibility(View.VISIBLE);

        String sub = info.subtitle();
        subtitleView.setText(sub);
        subtitleView.setVisibility(sub.isEmpty() ? View.GONE : View.VISIBLE);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        subtitleView.setPadding(0, NativeUi.dp(themed, 4), 0, 0);

        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription(sub.isEmpty() ? title : title + "，" + sub);
        row.setOnClickListener(v -> action.run());
    }

    /**
     * In Chrome 158+, mConnectionRow (Lvej.U) is nested inside an inner connection_wrapper LinearLayout
     * that becomes GONE on HTTP pages when ConnectionSecurityView is shown. Walk up to the outer
     * page_info_row_wrapper LinearLayout that directly holds PageInfoRowView / ConnectionSecurityView.
     */
    private static ViewGroup resolveRowContainer(View pageInfoView, View anchorRow) {
        if (!(anchorRow.getParent() instanceof ViewGroup immediate)) return null;
        ViewGroup candidate = immediate;
        ViewGroup current = immediate;
        for (int depth = 0; depth < 4 && current != null && current != pageInfoView; depth++) {
            if (current.getParent() instanceof ViewGroup outer && outer != pageInfoView) {
                if (hasNativePageInfoRow(outer)) candidate = outer;
                current = outer;
            } else {
                break;
            }
        }
        return candidate;
    }

    private static void hideRow(ViewGroup parent, View anchor, String key) {
        if (!ChromeHostResolver.has(key)) return;
        try {
            removeRow(parent, anchor, (int) ChromeHostResolver.get(key, null));
        } catch (RuntimeException | LinkageError failure) {
            HookInstaller.error(failure);
        }
    }

    // A late history result can call setVisibility(VISIBLE). Detach just this popup's row
    // so Chrome can finish binding it without restoring it or leaving a gap.
    static void removeRow(ViewGroup parent, View anchor, int id) {
        if (id <= 0) return;
        View row = parent.findViewById(id);
        if (row != null && row != anchor && row.getParent() == parent && row.getClass() == anchor.getClass()
                && !isOwnRow(row)) parent.removeView(row);
    }

    private static int lastNativeRowIndex(ViewGroup group) {
        int lastRow = -1;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (isOwnRow(child)) continue;
            String name = child.getClass().getName();
            if (ROW_CLASS.equals(name) || SECURITY_VIEW_CLASS.equals(name)) lastRow = i;
        }
        return lastRow;
    }

    private static boolean hasNativePageInfoRow(ViewGroup group) {
        return lastNativeRowIndex(group) >= 0;
    }

    private static int insertPosition(ViewGroup parent) {
        int lastRow = lastNativeRowIndex(parent);
        return lastRow >= 0 ? lastRow + 1 : parent.getChildCount();
    }

    private static boolean isOwnRow(View view) {
        Object tag = view.getTag();
        return TAG_SCRIPTS.equals(tag) || TAG_ADBLOCK.equals(tag);
    }

    private static Activity resolveActivity(Object contents, Context viewContext) {
        if (contents != null) {
            try {
                Object found = ChromeHostResolver.call("activity_from_contents", null, contents);
                if (found instanceof Activity act) return act;
            } catch (Throwable ignored) { }
        }
        Context current = viewContext;
        for (int depth = 0; depth < 16 && current != null; depth++) {
            if (current instanceof Activity act) return act;
            if (!(current instanceof ContextWrapper wrapper)) break;
            Context base = wrapper.getBaseContext();
            if (base == current) break;
            current = base;
        }
        return ChromeUiHooks.lastResumedActivity();
    }

    private static RowSummary computeScriptSummary(java.util.function.IntFunction<String> labeler, ScriptStore store, String url, String site, boolean privateTab) {
        if (privateTab && !store.incognitoScripts()) return new RowSummary("", labeler.apply(R.string.userscripts_are_disabled_in_incognito_tabs), Tone.MUTED);
        if (site.isEmpty()) return new RowSummary("", labeler.apply(R.string.userscripts_unavailable_on_this_page), Tone.MUTED);
        boolean globalEnabled = store.allowed("global");
        boolean siteEnabled = store.allowed("site:" + site);
        int matched = 0;
        if (globalEnabled && siteEnabled) {
            for (ScriptStore.Entry entry : store.all()) {
                if (store.runnable(entry, url)) matched++;
            }
        }
        return scriptSummary(labeler, globalEnabled, siteEnabled, matched);
    }

    public static RowSummary scriptSummary(java.util.function.IntFunction<String> labeler, boolean globalEnabled, boolean siteEnabled, int matchedCount) {
        if (!globalEnabled) return new RowSummary(labeler.apply(R.string.disabled_globally), "", Tone.WARNING);
        if (!siteEnabled) return new RowSummary(labeler.apply(R.string.paused_on_this_site), "", Tone.WARNING);
        if (matchedCount > 0) return new RowSummary(labeler.apply(R.string.matches_label) + matchedCount, "", Tone.ACCENT);
        return new RowSummary("", labeler.apply(R.string.no_matching_scripts_manage_scripts), Tone.MUTED);
    }

    private static RowSummary computeAdblockSummary(android.content.res.Resources strings, AdBlockService adblock, Object contents,
                                                    String url, String site, boolean privateTab) {
        if (privateTab && !adblock.incognitoEnabled()) return new RowSummary("", strings.getString(R.string.filtering_is_off_in_incognito_tabs), Tone.MUTED);
        if (site.isEmpty()) return new RowSummary("", strings.getString(R.string.filtering_unavailable_on_this_page), Tone.MUTED);
        boolean enabled = adblock.enabled();
        boolean siteEnabled = true;
        try { siteEnabled = adblock.siteEnabled(site); }
        catch (Exception ignored) { }
        String status = adblock.tabStatus(contents, site, strings);
        String blocked = adblock.tabBlocked(contents, url);
        return adblockSummary(strings::getString, enabled, siteEnabled, status, blocked);
    }

    public static RowSummary adblockSummary(java.util.function.IntFunction<String> labeler, boolean enabled, boolean siteEnabled, String status, String blocked) {
        if (!enabled) return new RowSummary(labeler.apply(R.string.off), "", Tone.WARNING);
        if (!siteEnabled) return new RowSummary(labeler.apply(R.string.site_allowed), "", Tone.WARNING);
        long count = 0;
        try { count = Long.parseLong(blocked); }
        catch (NumberFormatException ignored) { }
        if (count > 0) return new RowSummary(labeler.apply(R.string.blocked) + count, status, Tone.SUCCESS);
        return new RowSummary(labeler.apply(R.string.enabled), status, Tone.SUCCESS);
    }

    private static void openEntry(Activity activity, Object controller, View pageInfoView,
                                  NativeScriptUi ui, boolean adblock) {
        if (launchSubpage(activity, controller, pageInfoView, ui, adblock)) return;
        dismissPageInfo(controller);
        ui.post(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            if (adblock) ui.adblockPanel(activity);
            else ui.panel(activity);
        });
    }

    private static boolean launchSubpage(Activity activity, Object controller, View pageInfoView,
                                         NativeScriptUi ui, boolean adblock) {
        Method launch = launchMethod;
        Method removed = removedMethod;
        if (launch == null || removed == null) return false;
        Class<?> iface = launch.getParameterTypes()[0];
        if (!iface.isInterface()) return false;
        String title = adblock ? string(activity, R.string.adblock) : string(activity, R.string.userscripts);

        final View[] cachedView = {null};
        final Runnable[] cleanupRef = {null};
        final boolean[] subpageActive = {false};

        Object proxy = Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, (p, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "equals" -> args != null && args.length == 1 && p == args[0];
                    case "hashCode" -> System.identityHashCode(p);
                    case "toString" -> "ChromixPageInfoSubpage(" + title + ")";
                    default -> null;
                };
            }
            if (method.getParameterCount() == 0 && method.getReturnType() == String.class) {
                return title;
            }
            if (method.getParameterCount() == 0 && method.getReturnType() == View.class) {
                if (cachedView[0] == null) {
                    subpageActive[0] = true;
                    SubpageHolder built = buildSubpageView(activity, controller, ui, adblock,
                            () -> subpageActive[0] && !activity.isFinishing() && !activity.isDestroyed());
                    cachedView[0] = built.root;
                    cleanupRef[0] = built.session.cleanup();
                    built.root.post(built.session.start());
                }
                return cachedView[0];
            }
            if (method.equals(removed)) {
                subpageActive[0] = false;
                if (cleanupRef[0] != null) {
                    try { cleanupRef[0].run(); }
                    catch (Throwable ignored) { }
                    cleanupRef[0] = null;
                }
                cachedView[0] = null;
                ui.post(() -> {
                    if (pageInfoView.isAttachedToWindow()) {
                        try { attach(controller, ui); }
                        catch (Throwable ignored) { }
                    }
                });
                return null;
            }
            return defaultValue(method.getReturnType());
        });

        try {
            launch.invoke(controller, proxy);
            return true;
        } catch (Throwable failure) {
            subpageActive[0] = false;
            if (cleanupRef[0] != null) {
                try { cleanupRef[0].run(); } catch (Throwable ignored) { }
            }
            Log.w(ChromixPolicy.LOG_TAG, "PAGE_INFO_SUBPAGE_FAILED: " + failure.getClass().getSimpleName());
            return false;
        }
    }

    private static Object defaultValue(Class<?> returnType) {
        if (!returnType.isPrimitive() || returnType == void.class) return null;
        if (returnType == boolean.class) return false;
        if (returnType == int.class) return 0;
        if (returnType == long.class) return 0L;
        if (returnType == float.class) return 0f;
        if (returnType == double.class) return 0d;
        if (returnType == short.class) return (short) 0;
        if (returnType == byte.class) return (byte) 0;
        if (returnType == char.class) return '\0';
        return null;
    }

    private record SubpageHolder(View root, NativeScriptUi.PanelSession session) { }

    private static SubpageHolder buildSubpageView(Activity activity, Object controller, NativeScriptUi ui,
                                                  boolean adblock, java.util.function.BooleanSupplier showing) {
        Context ctx = ui.activeTabIncognito(activity)
                ? NativeUi.incognitoSettingsContext(activity) : NativeUi.settingsContext(activity);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        // Align 16dp horizontally with Chrome's PageInfo subpage header (0x7f080bb8 = 16dp);
        // keep bottom padding minimal because Chrome's FadingEdgeScrollView already adds 16dp.
        root.setPaddingRelative(NativeUi.dp(ctx, 16), NativeUi.dp(ctx, 2),
                NativeUi.dp(ctx, 16), NativeUi.dp(ctx, 2));

        LinearLayout banner = new LinearLayout(ctx);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackground(NativeUi.shape(ctx, NativeUi.secondaryContainer(ctx), 16));
        banner.setPaddingRelative(NativeUi.dp(ctx, 14), NativeUi.dp(ctx, 8),
                NativeUi.dp(ctx, 8), NativeUi.dp(ctx, 8));
        banner.setVisibility(View.GONE);
        banner.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams bannerLp = new LinearLayout.LayoutParams(-1, -2);
        bannerLp.bottomMargin = NativeUi.dp(ctx, 10);

        TextView bannerText = new TextView(ctx);
        bannerText.setTextSize(UiMetrics.CAPTION);
        bannerText.setTextColor(NativeUi.onSecondaryContainer(ctx));
        bannerText.setMaxLines(2);
        bannerText.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(0, -2, 1);
        textLp.setMarginEnd(NativeUi.dp(ctx, 8));
        banner.addView(bannerText, textLp);

        Button bannerBtn = ui.material.compactPrimaryButton(ctx);
        bannerBtn.setText(string(activity, R.string.reload_now));
        banner.addView(bannerBtn, new LinearLayout.LayoutParams(-2, -2));
        root.addView(banner, bannerLp);

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content, new LinearLayout.LayoutParams(-1, -2));

        NativeScriptUi.PanelHost host = new NativeScriptUi.PanelHost() {
            @Override public boolean isShowing() { return showing.getAsBoolean(); }
            @Override public void dismiss() { dismissPageInfo(controller); }
            @Override public void notifyChanged(String message, Runnable reloadAction) {
                bannerText.setText(message);
                if (reloadAction != null) {
                    bannerBtn.setVisibility(View.VISIBLE);
                    bannerBtn.setOnClickListener(v -> reloadAction.run());
                } else {
                    bannerBtn.setVisibility(View.GONE);
                    bannerBtn.setOnClickListener(null);
                }
                banner.setVisibility(View.VISIBLE);
            }
            @Override public boolean embedded() { return true; }
        };

        NativeScriptUi.PanelSession session = adblock
                ? AdBlockPanels.buildPanelContent(ui, activity, ctx, content, host)
                : ui.buildScriptPanelContent(activity, ctx, content, host);
        return new SubpageHolder(root, session);
    }

    private static void dismissPageInfo(Object controller) {
        try { ChromeHostResolver.call("page_info_dismiss", controller); }
        catch (Throwable ignored) { }
    }

    private static int iconTint(Context ctx, Tone tone) {
        return switch (tone) {
            case ACCENT -> NativeUi.accent(ctx);
            case SUCCESS -> NativeUi.success(ctx);
            case WARNING -> NativeUi.warning(ctx);
            case MUTED -> NativeUi.color(ctx, android.R.attr.textColorSecondary);
        };
    }
}
