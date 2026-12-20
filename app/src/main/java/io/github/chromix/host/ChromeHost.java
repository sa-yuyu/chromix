package io.github.chromix.host;

import android.app.Activity;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Stable contracts and bindings discovered from the installed APK. Missing capabilities fail independently. */
public final class ChromeHost {
    private ChromeHost() { }
    // Resolution is cached per actual host class/loader; no repeated scans in GM polling.
    private static final Map<Class<?>, Map<String, Method>> methods = new ConcurrentHashMap<>();

    public static Class<?> type(Object owner, String name) throws ClassNotFoundException {
        return Class.forName(name, false, owner.getClass().getClassLoader());
    }

    private static Method method(Class<?> type, String[] names, Class<?>... parameters) throws NoSuchMethodException {
        String key = String.join("/", names) + Arrays.toString(parameters);
        Map<String, Method> cache = methods.computeIfAbsent(type, ignored -> new ConcurrentHashMap<>());
        Method resolved = cache.get(key);
        if (resolved != null) return resolved;
        for (String name : names) for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Method method = current.getDeclaredMethod(name, parameters); method.setAccessible(true);
                cache.put(key, method); return method;
            } catch (NoSuchMethodException ignored) { }
        }
        throw new NoSuchMethodException(type.getName() + ": " + String.join("/", names));
    }

    public static boolean destroyed(Object contents) { return (Boolean) HostReflection.callMethod(contents, "isDestroyed"); }
    public static boolean incognito(Object contents) { return (Boolean) HostReflection.callMethod(contents, "isIncognito"); }
    public static Object mainFrame(Object contents) throws Exception { return ChromeHostResolver.call("main_frame", contents); }
    public static long nativePointer(Object frame) throws Exception { return ((Number) method(frame.getClass(),
            new String[]{"getNativePointer", "getNativePtr"}).invoke(frame)).longValue(); }
    public static boolean active(Object frame) throws Exception { return ((Number) ChromeHostResolver.call("frame_lifecycle", frame)).intValue() == 1; }

    public static String urlSpec(Object url) { return url == null ? null : (String) ChromeHostResolver.get("url_spec", url); }
    public static boolean urlValid(Object url) { return url != null && Boolean.TRUE.equals(ChromeHostResolver.get("url_valid", url)); }
    public static String frameUrl(Object frame) { return urlSpec(ChromeHostResolver.call("frame_url", frame)); }

    public static boolean matchesFrame(Object frame, int process, int routing) throws Exception {
        Object actual = ChromeHostResolver.call("frame_id", frame);
        if (actual == null) return false;
        Object event = actual.getClass().getConstructor(int.class, int.class).newInstance(process, routing);
        return event.equals(actual);
    }

    public static boolean committedNavigation(Object navigation) {
        return Boolean.TRUE.equals(ChromeHostResolver.get("nav_primary", navigation))
                && Boolean.TRUE.equals(ChromeHostResolver.get("nav_committed", navigation))
                && !Boolean.TRUE.equals(ChromeHostResolver.get("nav_error", navigation));
    }
    public static Object committedPage(Object navigation) { return ChromeHostResolver.get("nav_page", navigation); }

    public static Object observerOwner(Object observer) {
        Object result = null;
        Object observers = ChromeHostResolver.get("observer_list", observer);
        if (!(observers instanceof Iterable<?> iterable)) return null;
        java.util.Iterator<?> it = iterable.iterator();
        try {
            while (it.hasNext()) {
                Object registered = it.next();
                if (result != null || registered == null) continue;
                Object owner = ChromeHostResolver.get("observer_contents", registered);
                if (owner != null && ChromeHostResolver.call("observer_proxy", null, owner) == observer) result = owner;
            }
        } finally {
            // Exhaust Chromium's iterator so its active-iteration counter is released.
            while (it.hasNext()) it.next();
        }
        return result;
    }

    public static void evaluate(Object frame, String source, Object callback) {
        ChromeHostResolver.call("frame_evaluate", frame, source, callback);
    }

    public static Activity activity(Object contents) throws Exception {
        Activity activity = (Activity) ChromeHostResolver.call("activity_from_contents", null, contents);
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) throw new IllegalStateException("Chrome 窗口已关闭");
        return activity;
    }

    public static Object model(Activity activity) throws Exception {
        return model(activity, false);
    }

    public static Object model(Activity activity, boolean incognito) throws Exception {
        Object selector = ChromeHostResolver.call("tab_selector", activity);
        return ChromeHostResolver.call("selector_model", selector, incognito);
    }

    public static Object activeTab(Activity activity) throws Exception {
        return ChromeHostResolver.call("activity_tab", activity);
    }

    public static boolean foreground(Activity activity, Object contents) throws Exception {
        Object tab = activeTab(activity);
        return activity.hasWindowFocus() && tab != null && !ScriptBrowser.closed(tab)
                && HostReflection.callMethod(tab, "getWebContents") == contents;
    }

    public static Object open(Activity activity, String url, Object parent, int position, boolean active) throws Exception {
        return open(activity, url, parent, position, active, false);
    }

    public static Object open(Activity activity, String url, Object parent, int position, boolean active, boolean incognito) throws Exception {
        Object creator = ChromeHostResolver.call("tab_creator", activity, incognito);
        Class<?> params = type(activity, "org.chromium.content_public.browser.LoadUrlParams");
        Object load = params.getConstructor(String.class, int.class).newInstance(url, 0);
        // tab_model.h: FROM_LONGPRESS_FOREGROUND=4, FROM_LONGPRESS_BACKGROUND=5.
        return ChromeHostResolver.call("create_tab", creator, load, active ? 4 : 5, parent, position);
    }

    public static int tabId(Object tab) { return (Integer) HostReflection.callMethod(tab, "getId"); }
    public static void selectTab(Object model, int index) throws Exception {
        // TabModelJniBridge's @CalledByNative setIndex(int) preserves the source contract
        // and selects with FROM_USER, without resolving the obfuscated implementation.
        method(model.getClass(), new String[]{"setIndex"}, int.class).invoke(model, index);
    }
    public static void closeTab(Object tab) throws Exception {
        method(type(tab, "org.chromium.chrome.browser.tab.TabImpl"), new String[]{"closeTabFromNative"},
                type(tab, "org.chromium.chrome.browser.tab.Tab")).invoke(null, tab);
    }
}
