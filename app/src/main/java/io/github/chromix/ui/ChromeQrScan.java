// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.Toast;
import io.github.chromix.BuildConfig;
import io.github.chromix.R;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.HostReflection;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.script.ChromeFlag;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.UUID;
import java.util.WeakHashMap;

/** Only observes the two Chrome search boxes while their window is resumed. */
final class ChromeQrScan implements ViewTreeObserver.OnGlobalLayoutListener {
    static final String REQUEST = "chromix.qr.request", URL = "chromix.qr.url", LANGUAGE = "chromix.qr.language";
    private static final int CODE = 0x5143;
    private static final WeakHashMap<Activity, ChromeQrScan> windows = new WeakHashMap<>();
    private final WeakReference<Activity> owner;
    private final NativeScriptUi ui;
    private final int lens, location, search;
    private final ArrayList<WeakReference<ImageView>> changed = new ArrayList<>();
    private WeakReference<Object> source;
    private String request, confirmed;
    private boolean observing;

    private ChromeQrScan(Activity a, NativeScriptUi ui) {
        owner = new WeakReference<>(a);
        this.ui = ui;
        lens = id(a, "lens_camera_button");
        location = id(a, "location_bar");
        search = id(a, "search_box");
    }

    @android.annotation.SuppressLint("DiscouragedApi") // Resource IDs belong to the installed Chrome APK.
    private static int id(Activity a, String name) {
        return a.getResources().getIdentifier(name, "id", a.getPackageName());
    }

    static void resumed(Activity a, NativeScriptUi ui) {
        if (!"com.android.chrome".equals(a.getPackageName())
                || !"org.chromium.chrome.browser.ChromeTabbedActivity".equals(a.getClass().getName())) return;
        if (!ui.store.chrome(ChromeFlag.QR_SCAN)) {
            destroyed(a);
            return;
        }
        ChromeQrScan scan = windows.computeIfAbsent(a, key -> new ChromeQrScan(key, ui));
        View root = a.getWindow().getDecorView();
        if (!scan.observing && scan.lens != 0) {
            root.getViewTreeObserver().addOnGlobalLayoutListener(scan);
            scan.observing = true;
        }
        scan.onGlobalLayout();
        if (scan.confirmed != null) root.post(scan::open);
        else if (scan.request != null) {
            // The scanner was cancelled without delivering a result, e.g. after a process restart.
            scan.request = null;
        }
    }

    static void paused(Activity a) {
        ChromeQrScan scan = windows.get(a);
        if (scan == null) return;
        if (scan.observing) {
            a.getWindow().getDecorView().getViewTreeObserver().removeOnGlobalLayoutListener(scan);
            scan.observing = false;
        }
        scan.restore();
    }

    static void destroyed(Activity a) {
        paused(a);
        windows.remove(a);
    }

    private static Object regular(Activity a) {
        try {
            Object tab = ChromeHost.activeTab(a);
            if (!ScriptBrowser.closed(tab) && Boolean.FALSE.equals(HostReflection.callMethod(tab, "isIncognito")))
                return tab;
        } catch (Exception ignored) { }
        return null;
    }

    @Override public void onGlobalLayout() {
        Activity a = owner.get();
        if (!observing || a == null) return;
        try {
            if (!ui.store.chrome(ChromeFlag.QR_SCAN) || regular(a) == null) {
                restore();
                return;
            }
            View root = a.getWindow().getDecorView();
            update(root, location, "org.chromium.chrome.browser.omnibox.LocationBarLayout");
            update(root, search, "org.chromium.chrome.browser.ntp.search.SearchBoxContainerView");
        } catch (RuntimeException unavailable) {
            paused(a);
        }
    }

    private void update(View root, int container, String expected) {
        if (container == 0) return;
        View scope = root.findViewById(container);
        if (scope == null || !(scope.findViewById(lens) instanceof ImageView button)
                || !button.hasOnClickListeners() || !button.isShown()) return;
        for (ViewParent p = button.getParent(); p instanceof View view; p = p.getParent()) {
            for (Class<?> c = view.getClass(); c != null; c = c.getSuperclass()) {
                if (c.getName().equals(expected)) {
                    bind(button);
                    return;
                }
            }
            if (p == scope) break;
        }
    }

    private static View.OnClickListener listener(View v) {
        Object info = HostReflection.getObjectField(v, "mListenerInfo");
        return info == null ? null : (View.OnClickListener) HostReflection.getObjectField(info, "mOnClickListener");
    }

    private void bind(ImageView button) {
        View.OnClickListener original = listener(button);
        if (original == null) return;
        if (original instanceof Replacement existing) {
            if (button.getDrawable() != existing.icon) {
                existing.drawable = button.getDrawable();
                button.setImageDrawable(existing.icon);
            }
            return;
        }
        Replacement replacement = new Replacement(button, original);
        button.setOnClickListener(replacement);
        changed.removeIf(ref -> ref.get() == null || ref.get() == button);
        changed.add(new WeakReference<>(button));
        button.setImageDrawable(replacement.icon);
        button.setContentDescription(replacement.label);
        button.setTooltipText(replacement.label);
    }

    private void restore() {
        for (WeakReference<ImageView> ref : changed) {
            ImageView button = ref.get();
            if (button != null && listener(button) instanceof Replacement r) r.restore(button);
        }
        changed.clear();
    }

    private final class Replacement implements View.OnClickListener {
        final View.OnClickListener previous;
        Drawable drawable;
        final Drawable icon;
        final CharSequence description, tooltip, label;

        Replacement(ImageView v, View.OnClickListener previous) {
            this.previous = previous;
            drawable = v.getDrawable();
            description = v.getContentDescription();
            tooltip = v.getTooltipText();
            label = ModuleStrings.string(v.getContext(), R.string.qr_scan);
            icon = new ChromeUiIcon(v.getContext(), Icon.SCAN, 24);
            icon.setTint(NativeUi.accent(v.getContext()));
        }

        void restore(ImageView v) {
            v.setOnClickListener(previous);
            if (v.getDrawable() == icon) v.setImageDrawable(drawable);
            v.setContentDescription(description);
            v.setTooltipText(tooltip);
        }

        @Override public void onClick(View v) {
            Activity a = owner.get();
            if (a == null || !observing || !a.hasWindowFocus() || request != null) return;
            Object tab = regular(a);
            if (tab == null || !ui.store.chrome(ChromeFlag.QR_SCAN)) {
                restore((ImageView) v);
                previous.onClick(v);
                return;
            }
            source = new WeakReference<>(tab);
            request = UUID.randomUUID().toString();
            try {
                a.startActivityForResult(new Intent().setClassName(BuildConfig.APPLICATION_ID,
                        "io.github.chromix.ui.QrScanActivity").putExtra(REQUEST, request)
                        .putExtra(LANGUAGE, ModuleStrings.locale(a).toLanguageTag()), CODE);
            } catch (RuntimeException unavailable) {
                request = null;
                paused(a);
                Toast.makeText(a, ModuleStrings.string(a, R.string.qr_error), Toast.LENGTH_SHORT).show();
            }
        }
    }

    static boolean result(Activity a, int code, int result, Intent data) {
        if (code != CODE) return false;
        ChromeQrScan scan = windows.get(a);
        if (scan == null || scan.request == null) {
            if (result == Activity.RESULT_OK && data != null && data.getStringExtra(REQUEST) != null) {
                Toast.makeText(a, ModuleStrings.string(a, R.string.qr_stale), Toast.LENGTH_SHORT).show();
            }
            return true;
        }
        String expected = scan.request;
        scan.request = null;
        if (result == Activity.RESULT_OK && data != null && expected.equals(data.getStringExtra(REQUEST))) {
            scan.confirmed = data.getStringExtra(URL);
            if (scan.observing) a.getWindow().getDecorView().post(scan::open);
        }
        return true;
    }

    private void open() {
        Activity a = owner.get();
        String url = confirmed;
        confirmed = null;
        if (a == null || !observing || windows.get(a) != this || url == null) return;
        try {
            Object tab = regular(a);
            if (tab != null && source.get() == tab && ui.store.chrome(ChromeFlag.QR_SCAN)
                    && QrContent.link(url) != null) {
                Object model = ChromeHost.model(a);
                int end = (Integer) HostReflection.callMethod(model, "getCount");
                if (ChromeHost.open(a, url, tab, end, true) != null) return;
            }
        } catch (Exception ignored) { }
        Toast.makeText(a, ModuleStrings.string(a, R.string.qr_stale), Toast.LENGTH_SHORT).show();
    }
}
