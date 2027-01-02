// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;
import io.github.chromix.R;
import io.github.chromix.ui.BottomBarMenuModel.MenuEntry;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.host.BrowserTabs;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HostReflection;
import io.github.chromix.script.BottomToolbarConfig;
import java.lang.ref.WeakReference;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Owns the native menu delegate and the lifetime of one menu window. */
final class BottomBarMenuSheet {
    private static final IdentityHashMap<Object, Dialog> delegateOwners = new IdentityHashMap<>();
    private static WeakReference<Dialog> activeDialog;
    private static WeakReference<Activity> activeActivity;
    private static WeakReference<Object> activeDelegate;

    private BottomBarMenuSheet() {}

    static boolean isShowing(Activity activity) {
        if (activity == null || activeDialog == null || activeActivity == null) return false;
        Dialog dialog = activeDialog.get();
        Activity owner = activeActivity.get();
        return dialog != null && dialog.isShowing() && owner == activity;
    }

    static void dismissDelegateIfOwned(Object delegate, Dialog owner) {
        if (delegate != null && delegateOwners.get(delegate) == owner) {
            delegateOwners.remove(delegate);
            BottomBarMenuModel.dismissDelegate(delegate);
        }
    }

    static void claimDelegateOwner(Object delegate, Dialog owner) {
        if (delegate != null && owner != null) delegateOwners.put(delegate, owner);
    }

    static void dismissActive() {
        Dialog dialog = activeDialog == null ? null : activeDialog.get();
        Object delegate = activeDelegate == null ? null : activeDelegate.get();
        activeDialog = null;
        activeActivity = null;
        activeDelegate = null;
        if (dialog != null) {
            try {
                if (dialog.isShowing()) dialog.dismiss();
            } catch (Throwable ignored) {}
            dismissDelegateIfOwned(delegate, dialog);
        }
    }

    static void dismissIfActivity(Activity activity) {
        if (activity == null) return;
        Activity owner = activeActivity == null ? null : activeActivity.get();
        if (owner == activity) dismissActive();
    }

    static void show(Activity activity, NativeScriptUi ui, LinearLayout bar) {
        if (ui.alive(activity) && !tryShow(activity, ui, bar)) {
            Toast.makeText(activity, ModuleStrings.string(activity, R.string.unavailable), Toast.LENGTH_SHORT).show();
        }
    }

    static boolean tryShow(Activity activity, NativeScriptUi ui, LinearLayout bar) {
        if (!ui.alive(activity)) return false;
        if (isShowing(activity)) {
            dismissActive();
            return true;
        }
        dismissActive();

        Object delegate = ChromeBottomBarHooks.menuDelegate(activity);
        if (delegate == null) return false;

        BottomBarMenuModel.LiveMenu live;
        Object activeTab;
        boolean incognito = false;
        boolean regularTab = false;
        try {
            activeTab = ChromeHost.activeTab(activity);
            if (activeTab != null) {
                boolean isOtr = Boolean.TRUE.equals(HostReflection.callMethod(activeTab, "isIncognito"));
                incognito = isOtr;
                regularTab = !isOtr;
            }
            live = BottomBarMenuModel.readLiveEntries(activity, delegate);
        } catch (Throwable failure) {
            Log.i(ChromixPolicy.LOG_TAG, "US_BOTTOM_MENU_FAILED type=" + failure.getClass().getName());
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (frame.getClassName().startsWith("io.github.chromix")) {
                    Log.i(ChromixPolicy.LOG_TAG, "US_BOTTOM_MENU_AT " + frame);
                    break;
                }
            }
            return false;
        }

        boolean shown = false;
        try {
            boolean remember = regularTab;
            Map<String, String> catalogTitles = new LinkedHashMap<>();
            for (BottomToolbarConfig.CatalogEntry entry : ui.store.bottomMenuCatalog()) {
                catalogTitles.putIfAbsent(entry.key(), entry.title());
            }
            if (remember) rememberEntries(ui, live.entries(), catalogTitles);

            Context ctx = incognito ? NativeUi.darkSettingsContext(activity) : NativeUi.settingsContext(activity);
            MenuDialog dialog = new MenuDialog(ctx);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setTitle(ModuleStrings.forHost(activity).getString(R.string.bottom_bar_action_menu));

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable cardBg = NativeUi.shape(ctx, NativeUi.panelSurface(ctx), 0);
            float radius = NativeUi.dp(ctx, 30);
            cardBg.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
            card.setBackground(cardBg);
            card.setClipToOutline(true);
            View handle = (View) BottomSheet.addHandle(card, dialog).getParent();
            handle.getLayoutParams().height = NativeUi.dp(ctx, 48);
            BottomToolbarConfig config = ui.store.bottomToolbarConfig();
            List<MenuEntry> merged = menuEntries(ctx, live.entries(), config,
                    key -> buildPlaceholder(ctx, key, catalogTitles));
            BrowserTabs.Page page = null;
            String url = null;
            if (activeTab != null) {
                try {
                    url = ChromeHost.urlSpec(HostReflection.callMethod(activeTab, "getUrl"));
                    page = BrowserTabs.describe(activeTab);
                } catch (Exception | LinkageError ignored) { }
            }
            String initialUrl = url;
            boolean privateTab = incognito;
            var actions = new BottomMenuContent.Actions() {
                @Override public boolean current() {
                    return dialog.isShowing() && ui.alive(activity) && ui.activeTab(activity) == activeTab
                            && (initialUrl == null || ui.current(activity, activeTab, initialUrl));
                }
                @Override public void dismiss() { dialog.dismiss(); }
                @Override public Runnable copySiteUrl() {
                    if (!canCopySiteUrl(config, initialUrl)) return null;
                    return () -> NativeUi.copyText(ctx, card, ModuleStrings.string(ctx, R.string.url),
                            initialUrl, ModuleStrings.string(ctx, R.string.menu_url_copied), privateTab);
                }
                @Override public void select(MenuEntry entry) {
                    dialog.dismiss();
                    dispatchMenuClick(activity, delegate, entry.model(), entry.itemId(), ui);
                }
                @Override public void edit() {
                    dialog.dismiss();
                    ui.pages.openFromPanel(activity, BottomBarSettingsPage.MENU_ORDER_ROUTE);
                }
                @Override public void exit() {
                    ui.confirm(activity, ModuleStrings.string(ctx, R.string.menu_exit_confirm), null,
                            ModuleStrings.string(ctx, R.string.menu_exit), ModuleStrings.string(ctx, R.string.cancel),
                            () -> {
                                if (!current()) return;
                                dialog.dismiss();
                                activity.finishAndRemoveTask();
                            });
                }
                @Override public NativeScriptUi.PanelSession panel(boolean scripts, LinearLayout container,
                        NativeScriptUi.PanelHost host) {
                    return scripts ? ui.buildScriptPanelContent(activity, ctx, container, host)
                            : AdBlockPanels.buildPanelContent(ui, activity, ctx, container, host);
                }
            };
            dialog.menu = new BottomMenuContent(ctx, merged, page, actions);
            handle.setOnClickListener(v -> dialog.onBackPressed());
            card.addView(dialog.menu.scroll, new LinearLayout.LayoutParams(-1, -2));

            if (incognito) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dialog.setOnDismissListener(ignored -> {
                dialog.stopWatching();
                dialog.menu.close();
                card.removeAllViews();
                if (activeDialog != null && activeDialog.get() == dialog) {
                    activeDialog = null;
                    activeActivity = null;
                    activeDelegate = null;
                }
                dismissDelegateIfOwned(delegate, dialog);
            });

            claimDelegateOwner(delegate, dialog);
            activeDialog = new WeakReference<>(dialog);
            activeActivity = new WeakReference<>(activity);
            activeDelegate = new WeakReference<>(delegate);
            if (!BottomSheet.show(activity, dialog, card)) {
                delegateOwners.remove(delegate, dialog);
                activeDialog = null;
                activeActivity = null;
                activeDelegate = null;
                return false;
            }
            shown = true;
            dialog.watch(live.model(), () -> {
                if (delegateOwners.get(delegate) != dialog || !actions.current()
                        || ChromeHostResolver.get("app_menu_delegate_model_list", delegate) != live.model()) return;
                var entries = BottomBarMenuModel.extractEntries(activity, live.model());
                if (remember) rememberEntries(ui, entries, catalogTitles);
                dialog.menu.refresh(menuEntries(ctx, entries, config,
                        key -> buildPlaceholder(ctx, key, catalogTitles)));
            });
            return true;
        } finally {
            if (!shown) BottomBarMenuModel.dismissDelegate(delegate);
        }
    }

    private static void rememberEntries(NativeScriptUi ui, List<MenuEntry> entries, Map<String, String> titles) {
        Map<String, String> updates = new LinkedHashMap<>();
        for (MenuEntry entry : entries) {
            String key = BottomToolbarConfig.canonicalKey(entry.stableKey());
            if (!key.isEmpty() && !entry.title().isEmpty()) updates.putIfAbsent(key, entry.title());
        }
        updates.entrySet().removeIf(e -> e.getValue().equals(titles.get(e.getKey())));
        if (updates.isEmpty()) return;
        try {
            ui.store.updateBottomMenuCatalog(updates, false);
            titles.putAll(updates);
        } catch (Exception ignored) {}
    }

    static boolean canCopySiteUrl(BottomToolbarConfig config, String url) {
        if (!config.menuHidden().contains("info_menu_id") || url == null) return false;
        android.net.Uri uri = android.net.Uri.parse(url);
        return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                && !android.text.TextUtils.isEmpty(uri.getHost());
    }

    private static final class MenuDialog extends Dialog {
        BottomMenuContent menu;

        private Runnable unsubscribe, refresh;

        void watch(Object model, Runnable reload) {
            // Coalesce range notifications after Chrome finishes mutating the current list.
            refresh = () -> {
                if (!isShowing() || unsubscribe == null) return;
                try { reload.run(); }
                catch (RuntimeException | LinkageError unavailable) { stopWatching(); }
            };
            unsubscribe = BottomBarMenuModel.observe(model, () -> {
                if (refresh == null || !isShowing()) return;
                menu.scroll.removeCallbacks(refresh);
                menu.scroll.post(refresh);
            });
        }

        void stopWatching() {
            if (refresh != null) menu.scroll.removeCallbacks(refresh);
            refresh = null;
            if (unsubscribe != null) unsubscribe.run();
            unsubscribe = null;
        }

        MenuDialog(Context context) { super(context); }

        @Override public void onBackPressed() {
            if (menu == null || !menu.back()) super.onBackPressed();
        }
    }

    static FrameLayout tabActions(Context ctx, LinearLayout bar) {
        return new ToolbarActions(ctx, bar, 0, 2, 4);
    }

    /** Align controls with Chrome's slots. Without explicit indices, use the trailing slots. */
    private static final class ToolbarActions extends FrameLayout {
        private final int[] slots;
        private final LinearLayout bar;
        private final int[] location = new int[2];
        private final int[] starts = new int[BottomToolbarConfig.SLOT_COUNT];
        private boolean measuredSlots;

        ToolbarActions(Context ctx, LinearLayout bar, int... slots) {
            super(ctx);
            this.bar = bar;
            this.slots = slots;
            setMinimumHeight(NativeUi.dp(ctx, 48));
        }

        private boolean hasFiveSlots() {
            if (bar == null || bar.getWidth() == 0 || bar.getChildCount() < BottomToolbarConfig.SLOT_COUNT) return false;
            for (int i = 0; i < BottomToolbarConfig.SLOT_COUNT; i++) {
                View slot = bar.getChildAt(i);
                if (slot.getVisibility() != VISIBLE || slot.getWidth() == 0) return false;
            }
            return true;
        }

        private int slotCenter(int index, int width) {
            if (measuredSlots) {
                View slot = bar.getChildAt(index);
                return slot.getLeft() + slot.getWidth() / 2;
            }
            int count = BottomToolbarConfig.SLOT_COUNT;
            int column = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? count - 1 - index : index;
            int left = width * column / count;
            return left + (width * (column + 1) / count - left) / 2;
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int height = resolveSize(Math.max(getMinimumHeight(), bar == null ? 0 : bar.getHeight()), heightSpec);
            setMeasuredDimension(width, height);
            measuredSlots = hasFiveSlots();
            int count = BottomToolbarConfig.SLOT_COUNT;
            for (int i = 0; i < getChildCount(); i++) {
                int slotIndex = slots.length == 0 ? count - getChildCount() + i : slots[i];
                int slotWidth;
                if (slots.length != 0 && i == 1) {
                    // Fill the gap between the two 48dp tab controls, including in RTL.
                    int first = slotCenter(slots[0], width);
                    int last = slotCenter(slots[2], width);
                    int size = NativeUi.dp(getContext(), 48);
                    starts[i] = Math.min(first, last) - size / 2 + size;
                    slotWidth = Math.max(0, Math.abs(last - first) - size);
                } else if (measuredSlots) {
                    View slot = bar.getChildAt(slotIndex);
                    starts[i] = slot.getLeft();
                    slotWidth = slot.getWidth();
                } else {
                    // The bottom address bar has no slots. Also use equal widths before layout.
                    int column = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? count - 1 - slotIndex : slotIndex;
                    starts[i] = width * column / count;
                    slotWidth = width * (column + 1) / count - starts[i];
                }
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(slotWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
            }
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int offset = 0;
            if (measuredSlots && bar.isAttachedToWindow()) {
                getLocationOnScreen(location);
                int origin = location[0];
                bar.getLocationOnScreen(location);
                offset = location[0] - origin;
            }
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                int x = offset + starts[i];
                child.layout(x, 0, x + child.getMeasuredWidth(), child.getMeasuredHeight());
            }
        }
    }

    static List<MenuEntry> menuEntries(Context ctx, List<MenuEntry> liveEntries, BottomToolbarConfig config,
            java.util.function.Function<String, MenuEntry> placeholder) {
        // The built-in order positions Edit. Legacy orders without the key still get it last.
        var entries = new java.util.ArrayList<>(liveEntries);
        entries.add(new MenuEntry(0, BottomToolbarConfig.SYNTHETIC_EDIT,
                ModuleStrings.string(ctx, R.string.bottom_menu_edit_order), null, true, false, false, false, false, null));
        // The footer always uses the host setting, even if a legacy switch hid it.
        var hidden = new java.util.LinkedHashSet<>(config.menuHidden());
        hidden.remove("preferences_id");
        if (config.showSettingsTile()) {
            for (MenuEntry entry : liveEntries) {
                if (!"preferences_id".equals(BottomToolbarConfig.canonicalKey(entry.stableKey()))) continue;
                entries.add(new MenuEntry(entry.itemId(), BottomToolbarConfig.SYNTHETIC_SETTINGS,
                        ModuleStrings.string(ctx, R.string.settings), null, entry.enabled(), false, false,
                        entry.showBadge(), false, entry.model()));
                break;
            }
        }
        // Keep every saved slot intact when upgrading a layout created before Read aloud.
        List<String> order = config.menuOrder();
        if (!order.isEmpty() && !order.contains(BottomToolbarConfig.READ_ALOUD)) {
            order = new java.util.ArrayList<>(order);
            order.add(BottomToolbarConfig.READ_ALOUD);
        }
        return BottomToolbarConfig.mergeMenuItemsWithPlaceholders(entries, MenuEntry::stableKey,
                order, hidden, placeholder);
    }

    static MenuEntry buildPlaceholder(Context ctx, String canonKey, Map<String, String> catalogTitles) {
        // Chrome omits page-specific actions on the new tab page. Keep configured
        // cells in order, but never fabricate a site control or an unknown host action.
        if ("info_menu_id".equals(canonKey)) return null;
        int res = BottomBarSettingsPage.fallbackMenuLabelRes(canonKey);
        String title = res == 0 ? catalogTitles.get(canonKey) : ModuleStrings.string(ctx, res);
        if (title == null || title.isEmpty()) return null;
        return new MenuEntry(0, canonKey, title, null, false, false, false, false, false, null);
    }

    private static void dispatchMenuClick(Activity activity, Object delegate, Object model,
            int itemId, NativeScriptUi ui) {
        if (!ui.alive(activity)) return;
        Bundle extras = null;
        if (delegate != null && model != null && ChromeHostResolver.has("app_menu_item_extras")) {
            try {
                extras = (Bundle) ChromeHostResolver.call("app_menu_item_extras", delegate, model);
            } catch (Throwable ignored) {}
        }
        try {
            ChromeHostResolver.call("menu_click", activity, itemId, true, extras, null);
        } catch (Throwable failure) {
            Toast.makeText(activity, ModuleStrings.forHost(activity).getString(R.string.action_failed),
                    Toast.LENGTH_SHORT).show();
        }
    }

}
