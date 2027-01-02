package io.github.chromix.host;


import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.core.ReloadWorkers;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import io.github.chromix.host.HookCache.CachedState;

import java.io.*;
import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Modifier;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** One generation's immutable bindings. Expensive APK analysis never runs on Chrome's UI thread. */
public final class ChromeHostResolver {
    private static final long FIRST_DRAW_LIMIT_MS = 5000;
    private static volatile long firstDrawDeadline;
    private static volatile Runnable coldStartupListener;
    private static StartupInitialization startup;

    public static void prepareFirstDraw(Context context) {
        HookStatus.disabled("startup_frame");
        HookStatus.disabled(StartupInitialization.ID);
        if (!ChromixPolicy.PACKAGE.equals(context.getPackageName()) || startup != null) return;
        startup = new StartupInitialization(new Handler(Looper.getMainLooper()));
        startup.prefetch(context);
    }

    public static void onColdStartup(Runnable listener) {
        coldStartupListener = listener;
    }

    static void markColdStartup(Context context) {
        if (ready || !ChromixPolicy.PACKAGE.equals(context.getPackageName()) || firstDrawDeadline != 0) return;
        firstDrawDeadline = SystemClock.uptimeMillis() + FIRST_DRAW_LIMIT_MS;
        Runnable listener = coldStartupListener;
        if (listener != null) {
            Handler main = new Handler(Looper.getMainLooper());
            if (Looper.myLooper() == main.getLooper()) listener.run();
            else main.post(listener);
        }
    }

    public static void resumeStartupInitialization() {
        firstDrawDeadline = 0;
        StartupInitialization current = startup;
        startup = null;
        if (current != null) current.complete();
    }

    public static void deferInitialization(Class<?> tab) {
        long until = firstDrawDeadline;
        if (until != 0 && startup != null) startup.install(tab, until);
    }

    private static volatile boolean ready;
    private static volatile boolean capacityDetected;
    private static volatile boolean siteSearchDetected;
    private static volatile Map<String, AccessibleObject> bindings = Map.of();
    private static volatile Map<String, JniBinding> jniBindings = Map.of();
    private static volatile int[] siteSearchCtorOrder = new int[0];
    private static volatile Map<String, String> failures = Map.of();
    private static volatile Map<String, Integer> themeAttrs = Map.of();
    private static volatile String hostPackage = "";
    private static final Set<String> reported = ConcurrentHashMap.newKeySet();
    private ChromeHostResolver() { }

    public record JniBinding(Method method, int switchNum) {}

    public static boolean ready() { return ready; }
    public static long firstDrawDeadline() { return firstDrawDeadline; }
    static boolean capacityDetected() { return capacityDetected; }
    static boolean siteSearchDetected() { return siteSearchDetected; }
    static boolean stableChrome() { return ChromixPolicy.PACKAGE.equals(hostPackage); }
    public static boolean has(String key) { return bindings.containsKey(key) || jniBindings.containsKey(key); }
    public static JniBinding requireJni(String key) {
        JniBinding found = jniBindings.get(key);
        if (found != null) return found;
        String reason = ready ? failures.getOrDefault(key, "Unavailable") : "Preparing";
        if (reported.add(key + ":" + reason)) HookInstaller.log("HOST_JNI_UNAVAILABLE key=" + key + " reason=" + reason);
        throw new IllegalStateException("Chrome JNI 入口不可用：" + key + " (" + reason + ")");
    }
    public static int[] siteSearchCtorOrder() { return siteSearchCtorOrder; }
    public static int themeAttr(Context host, String name) {
        if (host == null || name == null || hostPackage.isEmpty() || !hostPackage.equals(host.getPackageName())) {
            return 0;
        }
        return themeAttrs.getOrDefault(name, 0);
    }
    // CommandLine is initialized before split startup. Only consult the current APK's bindings.
    static boolean shortcutCapacity(Context context) throws Exception {
        CachedState state = HookCache.open(context).current();
        return state != null && state.dex().members().containsKey("ntp_under_limit")
                && NtpCapacity.current(new File(context.getApplicationInfo().sourceDir), state.capacityBuild());
    }
    static boolean siteSearchReady(Context context) throws Exception {
        CachedState state = HookCache.open(context).current();
        return state != null && state.dex().members().containsKey("site_search_flag_enabled")
                && NtpCapacity.current(new File(context.getApplicationInfo().sourceDir), state.siteSearchBuild());
    }

    static String homepage(Context context) {
        try {
            Method manager, getter;
            Field spec;
            if (has("homepage_manager") && has("homepage_url") && has("url_spec")) {
                manager = require("homepage_manager");
                getter = require("homepage_url");
                spec = requireField("url_spec");
            } else {
                CachedState state = HookCache.open(context).current();
                if (state == null) return "";
                var members = state.dex().members();
                if (!members.keySet().containsAll(List.of("homepage_manager", "homepage_url", "url_spec"))) return "";
                ClassLoader loader = context.getClassLoader();
                manager = (Method) bind(members.get("homepage_manager"), loader);
                getter = (Method) bind(members.get("homepage_url"), loader);
                spec = (Field) bind(members.get("url_spec"), loader);
            }
            Object page = getter.invoke(manager.invoke(null), false, false);
            if (page == null) return "";
            String value = (String) spec.get(page);
            if (value == null || !(value.startsWith("https://") || value.startsWith("http://"))) return "";
            return io.github.chromix.core.StartupHomepage.normalize(value);
        } catch (Exception | LinkageError failure) {
            HookInstaller.log("STARTUP_HOMEPAGE skipped: " + failure.getClass().getSimpleName());
            return "";
        }
    }

    // Activity creation can precede full binding. Never scan DEX or wait for the resolver here.
    static StartupNewTab.Target startupTarget(Context context, boolean keep, boolean reuse) throws Exception {
        String entry = keep ? "startup_ntp" : "startup_load_state";
        if (has(entry) && has("startup_selector") && has("startup_private") && (keep || has("startup_orchestrator")))
            return new StartupNewTab.Target(require(entry), requireField("startup_selector"), require("startup_private"),
                    keep ? null : requireField("startup_orchestrator"),
                    keep && has("startup_last_url") ? requireField("startup_last_url") : null,
                    reuse && StartupTabQueue.KEYS.stream().allMatch(ChromeHostResolver::has)
                            ? new StartupTabQueue(requireField("startup_store"), requireField("startup_pending"),
                            requireField("startup_url"), requireField("startup_privacy"), requireField("startup_merge")) : null);
        CachedState state = HookCache.open(context).current();
        if (state == null) return null;
        var members = state.dex().members();
        if (!members.keySet().containsAll(List.of(entry, "startup_selector", "startup_private"))
                || (!keep && !members.containsKey("startup_orchestrator"))) return null;
        ClassLoader loader = context.getClassLoader();
        return new StartupNewTab.Target((Method) bind(members.get(entry), loader),
                (Field) bind(members.get("startup_selector"), loader), (Method) bind(members.get("startup_private"), loader),
                keep ? null : (Field) bind(members.get("startup_orchestrator"), loader),
                keep && members.containsKey("startup_last_url") ? (Field) bind(members.get("startup_last_url"), loader) : null,
                reuse && members.keySet().containsAll(StartupTabQueue.KEYS)
                        ? new StartupTabQueue((Field) bind(members.get("startup_store"), loader),
                        (Field) bind(members.get("startup_pending"), loader), (Field) bind(members.get("startup_url"), loader),
                        (Field) bind(members.get("startup_privacy"), loader), (Field) bind(members.get("startup_merge"), loader)) : null);
    }
    public static void prepare(Context context, ClassLoader loader, Runnable complete) {
        hostPackage = context.getPackageName();
        HostScanTiming timing = new HostScanTiming();
        Handler main = new Handler(Looper.getMainLooper());
        ReloadWorkers.thread(() -> {
            timing.mark("dispatch");
            Map<String, AccessibleObject> methods = new LinkedHashMap<>();
            Map<String, JniBinding> resolvedJni = new LinkedHashMap<>();
            int[] resolvedCtorOrder = new int[0];
            Map<String, String> errors = new LinkedHashMap<>();
            Map<String, Integer> resolvedTheme = Map.of();
            try {
                HookCache cache = HookCache.open(context);
                timing.mark("open");
                CachedState state = cache.current();
                timing.mark("fastRead");
                boolean cached = state != null && bindAll(state.dex(), loader, methods, resolvedJni, errors, true);
                timing.mark("fastBind");
                File base = new File(context.getApplicationInfo().sourceDir);
                boolean refresh = !cached || state.capacityBuild() == null || state.siteSearchBuild() == null
                        || (!state.capacityBuild().isEmpty() && !NtpCapacity.current(base, state.capacityBuild()))
                        || (!state.siteSearchBuild().isEmpty() && !NtpCapacity.current(base, state.siteSearchBuild()));
                timing.mark("nativeCheck");
                String fingerprint = cache.fastKey;
                if (refresh) {
                    // Hashing the full APK can itself outlast the first frame. Share one
                    // deadline across windows, including recreation during discovery.
                    if (!cached && stableChrome()) {
                        markColdStartup(context);
                    }
                    fingerprint = HookCache.fingerprint(cache.apks);
                    timing.mark("fingerprint");
                    if (!cached) {
                        state = cache.byContent(fingerprint);
                        timing.mark("contentRead");
                        cached = state != null && bindAll(state.dex(), loader, methods, resolvedJni, errors, true);
                        timing.mark("contentBind");
                    }
                    if (!cached) {
                        var dex = ChromeDexIndex.scan(cache.apks, timing.dexSteps());
                        timing.mark("dexResult");
                        state = new CachedState(dex, ChromeThemeAttrs.scan(cache.apks));
                        timing.mark("theme");
                        bindAll(state.dex(), loader, methods, resolvedJni, errors, false);
                        timing.mark("bind");
                    }
                    boolean needCapacity = stableChrome() && methods.containsKey("ntp_under_limit");
                    boolean needSiteSearch = stableChrome() && methods.containsKey("site_search_flag_enabled");
                    NtpCapacity.ScanResult elf = (needCapacity || needSiteSearch) ? NtpCapacity.scanAll(base) : NtpCapacity.ScanResult.EMPTY;
                    timing.mark("nativeScan");
                    String capacity = needCapacity ? elf.capacityBuild() : "";
                    String siteSearch = needSiteSearch ? elf.siteSearchBuild() : "";
                    state = new CachedState(state.dex(), state.themeAttrs(), capacity, siteSearch);
                    cache.publish(fingerprint, state);
                    timing.mark("publish");
                }
                resolvedCtorOrder = parseCtorOrder(state.dex().siteSearchCtorOrder());
                resolvedTheme = state.themeAttrs();
                String build = state.capacityBuild();
                String ssBuild = state.siteSearchBuild();
                capacityDetected = build != null && !build.isEmpty() && methods.containsKey("ntp_under_limit");
                siteSearchDetected = ssBuild != null && !ssBuild.isEmpty() && methods.containsKey("site_search_flag_enabled");
                HookInstaller.log("HOST_RESOLVE source=" + (cached ? "cache" : "dex") + " available=" + methods.size()
                        + " jni=" + resolvedJni.size() + " unavailable=" + errors.keySet()
                        + " themeAttrs=" + resolvedTheme.size() + " apk=" + fingerprint.substring(0, 12));
            } catch (Exception | LinkageError error) {
                for (String key : ChromeDexIndex.KEYS) errors.putIfAbsent(key, error.getClass().getSimpleName());
                for (String key : ChromeDexSearchEngines.JNI_KEYS) errors.putIfAbsent(key, error.getClass().getSimpleName());
                HookInstaller.log("HOST_RESOLVE_FAILED type=" + error.getClass().getName());
            } finally {
                bindings = Map.copyOf(methods); jniBindings = Map.copyOf(resolvedJni);
                siteSearchCtorOrder = resolvedCtorOrder;
                failures = Map.copyOf(errors); themeAttrs = Map.copyOf(resolvedTheme);
                timing.mark("finalizeBindings");
                main.post(() -> {
                    timing.mark("mainQueue");
                    ready = true;
                    try {
                        complete.run();
                    } finally {
                        resumeStartupInitialization();
                        timing.finish();
                    }
                });
            }
        }, "Chrome-host-resolver").start();
    }
    public static Method require(String key) { return (Method) binding(key); }
    public static java.lang.reflect.Constructor<?> requireConstructor(String key) { return (java.lang.reflect.Constructor<?>) binding(key); }
    public static Field requireField(String key) { return (Field) binding(key); }
    public static Object get(String key, Object receiver) {
        try { return requireField(key).get(receiver); }
        catch (ReflectiveOperationException error) { throw new HostReflection.Failure(error); }
    }
    public static void set(String key, Object receiver, Object value) {
        try { requireField(key).set(receiver, value); }
        catch (ReflectiveOperationException error) { throw new HostReflection.Failure(error); }
    }
    private static AccessibleObject binding(String key) {
        AccessibleObject member = bindings.get(key);
        if (member != null) return member;
        String reason = ready ? failures.getOrDefault(key, "Unavailable") : "Preparing";
        if (reported.add(key + ":" + reason)) HookInstaller.log("HOST_BINDING_UNAVAILABLE key=" + key + " reason=" + reason);
        throw new IllegalStateException("Chrome 入口不可用：" + key + " (" + reason + ")");
    }
    public static Object call(String key, Object receiver, Object... args) {
        try { return require(key).invoke(receiver, args); }
        catch (java.lang.reflect.InvocationTargetException failure) { throw new HostReflection.Failure(failure.getCause()); }
        catch (ReflectiveOperationException failure) { throw new HostReflection.Failure(failure); }
    }
    private static boolean bindAll(ChromeDexIndex.Result result, ClassLoader loader,
                                   Map<String, AccessibleObject> methods, Map<String, JniBinding> jni,
                                   Map<String, String> errors, boolean fromCache) {
        methods.clear();
        jni.clear();
        errors.clear();
        for (var entry : result.members().entrySet()) {
            try { methods.put(entry.getKey(), bind(entry.getValue(), loader)); }
            catch (ReflectiveOperationException | LinkageError error) {
                errors.put(entry.getKey(), error.getClass().getSimpleName());
            }
        }
        for (var entry : result.jniTargets().entrySet()) {
            try {
                Method m = (Method) bind(entry.getValue().method(), loader);
                jni.put(entry.getKey(), new JniBinding(m, entry.getValue().switchNum()));
            } catch (ReflectiveOperationException | LinkageError error) {
                errors.put(entry.getKey(), error.getClass().getSimpleName());
            }
        }
        boolean valid = errors.isEmpty();
        errors.putAll(result.failures());
        if (!valid && fromCache) { methods.clear(); jni.clear(); errors.clear(); }
        return valid;
    }

    private static int[] parseCtorOrder(String encoded) {
        if (encoded == null || encoded.isEmpty()) return new int[0];
        String[] parts = encoded.split(",");
        if (parts.length != 5) return new int[0];
        int[] order = new int[5];
        try {
            for (int i = 0; i < 5; i++) {
                int value = Integer.parseInt(parts[i]);
                if (value < 0 || value >= 5) return new int[0];
                order[i] = value;
            }
            return order;
        } catch (NumberFormatException ignored) {
            return new int[0];
        }
    }
    static AccessibleObject bind(ChromeDexIndex.Member member, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> owner = type(member.owner(), loader);
        if (member.isField()) {
            Field field = HostReflection.declaredField(owner, member.name());
            if (field.getType() != type(member.result(), loader)
                    || Modifier.isStatic(field.getModifiers()) != member.isStatic()) throw new NoSuchFieldException("Host shape changed");
            field.setAccessible(true); return field;
        }
        Class<?>[] parameters = new Class<?>[member.parameters().size()];
        for (int i = 0; i < parameters.length; i++) parameters[i] = type(member.parameters().get(i), loader);
        if ("<init>".equals(member.name())) {
            java.lang.reflect.Constructor<?> ctor = owner.getDeclaredConstructor(parameters);
            ctor.setAccessible(true);
            return ctor;
        }
        // Exact lookup avoids resolving unrelated Android APIs absent on older devices.
        Method method = HostReflection.declaredMethod(owner, member.name(), parameters);
        if (method.getReturnType() != type(member.result(), loader)
                || Modifier.isStatic(method.getModifiers()) != member.isStatic()) throw new NoSuchMethodException("Host shape changed");
        method.setAccessible(true); return method;
    }
    private static Class<?> type(String descriptor, ClassLoader loader) throws ClassNotFoundException {
        return switch (descriptor) {
            case "V" -> void.class; case "Z" -> boolean.class; case "I" -> int.class;
            case "J" -> long.class; case "B" -> byte.class; case "S" -> short.class;
            case "C" -> char.class; case "F" -> float.class; case "D" -> double.class;
            default -> Class.forName(descriptor.startsWith("L")
                    ? descriptor.substring(1, descriptor.length() - 1).replace('/', '.') : descriptor.replace('/', '.'), false, loader);
        };
    }
}
