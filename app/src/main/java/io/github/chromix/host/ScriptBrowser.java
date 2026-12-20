package io.github.chromix.host;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.Html;

import java.nio.charset.StandardCharsets;

/** Browser operations; version-specific entry points live in ChromeHost. */
public final class ScriptBrowser {
    public static Activity activity(Object contents) throws Exception { return ChromeHost.activity(contents); }

    public static void clipboard(Object contents, String name, String text, String mime) throws Exception {
        if (text.getBytes(StandardCharsets.UTF_8).length > 64 * 1024) throw new IllegalArgumentException("剪贴板内容超过 64 KiB");
        ClipData clip;
        if (mime.equals("text/plain")) clip = ClipData.newPlainText(name, text);
        else if (mime.equals("text/html")) clip = ClipData.newHtmlText(name, Html.fromHtml(text, Html.FROM_HTML_MODE_LEGACY), text);
        else throw new IllegalArgumentException("仅支持文本或 HTML 剪贴板");
        ClipboardManager manager = (ClipboardManager) activity(contents).getSystemService(Context.CLIPBOARD_SERVICE);
        if (manager == null) throw new IllegalStateException("剪贴板不可用");
        manager.setPrimaryClip(clip);
    }

    // When Chrome discards a batch of background renderers, retrying all of them
    // can starve first navigation. Only defer retries for confirmed hidden owners.
    // Independent of page-controlled window.opener. The flag follows WebContents across
    // navigations and CDP reconnects; the value must never retain the key.
    private static final java.util.Map<Object, Boolean> OPENED_WITH_OPENER =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    static void rememberOpener(Object contents) {
        if (contents != null) OPENED_WITH_OPENER.put(contents, Boolean.TRUE);
    }

    public static boolean openedWithOpener(Object contents) {
        return contents != null && OPENED_WITH_OPENER.containsKey(contents);
    }

    public static boolean hiddenTab(Object contents) {
        try {
            return Boolean.TRUE.equals(HostReflection.callMethod(findTab(contents), "isHidden"));
        } catch (Exception | LinkageError unavailable) {
            return false;
        }
    }

    public static Object findTab(Object contents) throws Exception {
        Activity owner = activity(contents);
        boolean incognito = ChromeHost.incognito(contents);
        Object model = ChromeHost.model(owner, incognito);
        int count = (Integer) HostReflection.callMethod(model, "getCount");
        for (int i = 0; i < count; i++) {
            Object tab = HostReflection.callMethod(model, "getTabAt", i);
            if (tab != null && !closed(tab) && HostReflection.callMethod(tab, "getWebContents") == contents) return tab;
        }
        throw new IllegalStateException("来源标签页已关闭");
    }

    public static Object open(Object contents, String address, boolean active, boolean insert, boolean setParent) throws Exception {
        String url = io.github.chromix.core.RemoteUrls.navigationUrl(address);
        Activity owner = activity(contents);
        boolean incognito = ChromeHost.incognito(contents);
        Object model = ChromeHost.model(owner, incognito);
        int count = (Integer) HostReflection.callMethod(model, "getCount"), position = count;
        Object parent = null;
        for (int i = 0; i < count; i++) {
            Object candidate = HostReflection.callMethod(model, "getTabAt", i);
            if (candidate != null && HostReflection.callMethod(candidate, "getWebContents") == contents) {
                parent = candidate; if (insert) position = i + 1; break;
            }
        }
        if (parent == null) throw new IllegalStateException("来源标签页已关闭");
        Object opened = ChromeHost.open(owner, url, setParent ? parent : null, position, active, incognito);
        if (opened == null) throw new IllegalStateException("Chrome 未创建标签页");
        return opened;
    }

    public static boolean closed(Object tab) {
        return tab == null || (Boolean) HostReflection.callMethod(tab, "isDestroyed")
                || (Boolean) HostReflection.callMethod(tab, "isClosing");
    }

    public static void focus(Object contents) throws Exception {
        Activity owner = activity(contents);
        boolean incognito = ChromeHost.incognito(contents);
        Object tab = findTab(contents), model = ChromeHost.model(owner, incognito);
        int count = (Integer) HostReflection.callMethod(model, "getCount");
        for (int i = 0; i < count; i++) {
            if (HostReflection.callMethod(model, "getTabAt", i) != tab) continue;
            // TabModelSelector.selectModel(boolean) is R8-obfuscated in Chrome release APKs
            // without a verified DEX binding yet, so select within the tab's own model only.
            ChromeHost.selectTab(model, i);
            if (!owner.hasWindowFocus()) {
                android.app.ActivityManager manager = owner.getSystemService(android.app.ActivityManager.class);
                if (manager != null) for (android.app.ActivityManager.AppTask task : manager.getAppTasks()) {
                    android.app.ActivityManager.RecentTaskInfo info = task.getTaskInfo();
                    int taskId = android.os.Build.VERSION.SDK_INT >= 29 ? info.taskId : info.id;
                    if (taskId == owner.getTaskId()) {
                        task.moveToFront(); break;
                    }
                }
            }
            return;
        }
        throw new IllegalStateException("来源标签页已关闭");
    }

    public static void close(Object tab) throws Exception {
        if (closed(tab)) return;
        ChromeHost.closeTab(tab);
    }
}
