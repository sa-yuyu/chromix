package io.github.chromix.host;


import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.core.ReloadWorkers;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;

import java.io.*;
import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** One generation's immutable bindings. Expensive APK analysis never runs on Chrome's UI thread. */
public final class ChromeHostResolver {
    private static volatile boolean ready;
    private static volatile boolean capacityDetected;
    private static volatile Map<String, AccessibleObject> bindings = Map.of();
    private static volatile Map<String, String> failures = Map.of();
    private static volatile Map<String, Integer> themeAttrs = Map.of();
    private static volatile String hostPackage = "";
    private static final Set<String> reported = ConcurrentHashMap.newKeySet();
    record CachedState(ChromeDexIndex.Result dex, Map<String, Integer> themeAttrs, String capacityBuild) {
        CachedState(ChromeDexIndex.Result dex, Map<String, Integer> themeAttrs) {
            this(dex, themeAttrs, null);
        }
    }
    private ChromeHostResolver() { }

    public static boolean ready() { return ready; }
    static boolean capacityDetected() { return capacityDetected; }
    static boolean stableChrome() { return ChromixPolicy.PACKAGE.equals(hostPackage); }
    public static boolean has(String key) { return bindings.containsKey(key); }
    public static int themeAttr(Context host, String name) {
        if (host == null || name == null || hostPackage.isEmpty() || !hostPackage.equals(host.getPackageName())) {
            return 0;
        }
        return themeAttrs.getOrDefault(name, 0);
    }
    private static List<File> hostApks(Context context) {
        List<File> apks = new ArrayList<>();
        var info = context.getApplicationInfo();
        apks.add(new File(info.sourceDir));
        if (info.splitSourceDirs != null) for (String split : info.splitSourceDirs) apks.add(new File(split));
        apks.sort(Comparator.comparing(File::getAbsolutePath));
        return apks;
    }
    private static AtomicFile hostCache(Context context) {
        return new AtomicFile(new File(context.getCodeCacheDir(), "chromix-host-bindings.properties"));
    }

    // CommandLine is initialized before split startup. Only consult the current APK's bindings.
    static boolean shortcutCapacity(Context context) throws Exception {
        CachedState state = read(hostCache(context), "fastFingerprint", fastFingerprint(hostApks(context)));
        return state != null && state.dex().members().containsKey("ntp_under_limit")
                && NtpCapacity.current(new File(context.getApplicationInfo().sourceDir), state.capacityBuild());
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
                CachedState state = read(hostCache(context), "fastFingerprint", fastFingerprint(hostApks(context)));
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
        CachedState state = read(hostCache(context), "fastFingerprint", fastFingerprint(hostApks(context)));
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
        ReloadWorkers.thread(() -> {
            Map<String, AccessibleObject> methods = new LinkedHashMap<>();
            Map<String, String> errors = new LinkedHashMap<>();
            Map<String, Integer> resolvedTheme = Map.of();
            try {
                List<File> apks = hostApks(context);
                String fastKey = fastFingerprint(apks);
                AtomicFile cache = hostCache(context);
                CachedState cachedState = read(cache, "fastFingerprint", fastKey);
                boolean cached = cachedState != null && valid(cachedState.dex(), loader);
                File base = new File(context.getApplicationInfo().sourceDir);
                boolean refresh = !cached || cachedState.capacityBuild() == null
                        || (!cachedState.capacityBuild().isEmpty() && !NtpCapacity.current(base, cachedState.capacityBuild()));
                String fingerprint = fastKey;
                if (refresh) {
                    fingerprint = fingerprint(apks);
                    cachedState = read(cache, "fingerprint", fingerprint);
                    cached = cachedState != null && valid(cachedState.dex(), loader);
                    if (!cached) {
                        cachedState = new CachedState(ChromeDexIndex.scan(apks), ChromeThemeAttrs.scan(apks));
                    }
                }
                ChromeDexIndex.Result result = cachedState.dex();
                resolvedTheme = cachedState.themeAttrs();
                for (var entry : result.members().entrySet()) {
                    try { methods.put(entry.getKey(), bind(entry.getValue(), loader)); }
                    catch (ReflectiveOperationException | LinkageError error) { errors.put(entry.getKey(), error.getClass().getSimpleName()); }
                }
                errors.putAll(result.failures());
                String build = cachedState.capacityBuild();
                if (refresh) {
                    build = stableChrome() && methods.containsKey("ntp_under_limit") ? NtpCapacity.scan(base) : "";
                    write(cache, fastKey, fingerprint, new CachedState(result, resolvedTheme, build));
                }
                capacityDetected = !build.isEmpty() && methods.containsKey("ntp_under_limit");
                HookInstaller.log("HOST_RESOLVE source=" + (cached ? "cache" : "dex") + " available=" + methods.size()
                        + " unavailable=" + errors.keySet() + " themeAttrs=" + resolvedTheme.size()
                        + " apk=" + fingerprint.substring(0, 12));
            } catch (Exception | LinkageError error) {
                for (String key : ChromeDexIndex.KEYS) errors.putIfAbsent(key, error.getClass().getSimpleName());
                HookInstaller.log("HOST_RESOLVE_FAILED type=" + error.getClass().getName());
            } finally {
                bindings = Map.copyOf(methods); failures = Map.copyOf(errors); themeAttrs = Map.copyOf(resolvedTheme);
                new Handler(Looper.getMainLooper()).post(() -> {
                    ready = true;
                    complete.run();
                });
            }
        }, "Chrome-host-resolver").start();
    }
    public static Method require(String key) { return (Method) binding(key); }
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
    private static boolean valid(ChromeDexIndex.Result result, ClassLoader loader) {
        for (ChromeDexIndex.Member member : result.members().values()) {
            try { bind(member, loader); }
            catch (ReflectiveOperationException | LinkageError error) { return false; }
        }
        return true;
    }
    private static AccessibleObject bind(ChromeDexIndex.Member member, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> owner = type(member.owner(), loader);
        if (member.isField()) {
            Field field = owner.getDeclaredField(member.name());
            if (field.getType() != type(member.result(), loader)
                    || Modifier.isStatic(field.getModifiers()) != member.isStatic()) throw new NoSuchFieldException("Host shape changed");
            field.setAccessible(true); return field;
        }
        Class<?>[] parameters = new Class<?>[member.parameters().size()];
        for (int i = 0; i < parameters.length; i++) parameters[i] = type(member.parameters().get(i), loader);
        // Exact lookup avoids resolving unrelated Android APIs absent on older devices.
        Method method = owner.getDeclaredMethod(member.name(), parameters);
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
    static String fastFingerprint(List<File> apks) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(("chrome-host-fast:" + ChromeDexIndex.SCHEMA).getBytes(StandardCharsets.UTF_8));
        for (File apk : apks) {
            digest.update(("\n" + apk.getAbsolutePath() + ":" + apk.length() + ":" + apk.lastModified()).getBytes(StandardCharsets.UTF_8));
        }
        StringBuilder hex = new StringBuilder();
        for (byte value : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", value & 255));
        return hex.toString();
    }
    static String fingerprint(List<File> apks) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(("chrome-host-schema:" + ChromeDexIndex.SCHEMA).getBytes(StandardCharsets.UTF_8));
        byte[] buffer = new byte[64 * 1024];
        for (File apk : apks) {
            digest.update(("\n" + apk.getName() + ":" + apk.length() + "\n").getBytes(StandardCharsets.UTF_8));
            try (InputStream input = new FileInputStream(apk)) {
                int count; while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
            }
        }
        StringBuilder hex = new StringBuilder();
        for (byte value : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", value & 255));
        return hex.toString();
    }
    static CachedState read(AtomicFile cache, String keyName, String expected) {
        try (InputStream input = cache.openRead()) {
            Properties values = new Properties(); values.load(input);
            if (!expected.equals(values.getProperty(keyName))) return null;
            Map<String, ChromeDexIndex.Member> members = new LinkedHashMap<>();
            Map<String, String> errors = new LinkedHashMap<>();
            for (String key : ChromeDexIndex.KEYS) {
                String encoded = values.getProperty("member." + key);
                if (encoded != null) members.put(key, ChromeDexIndex.Member.decode(encoded));
                else {
                    String error = values.getProperty("error." + key);
                    if (error == null) return null;
                    errors.put(key, error);
                }
            }
            Map<String, Integer> theme = new LinkedHashMap<>();
            for (String role : ChromeThemeAttrs.ROLES) {
                String encoded = values.getProperty("theme." + role);
                if (encoded != null && !encoded.isEmpty()) {
                    theme.put(role, Integer.parseUnsignedInt(encoded, 16));
                }
            }
            return new CachedState(new ChromeDexIndex.Result(Map.copyOf(members), Map.copyOf(errors)),
                    Map.copyOf(theme), values.getProperty("ntpCapacityBuildId"));
        } catch (IOException | RuntimeException error) { return null; }
    }
    static void write(AtomicFile cache, String fastKey, String fingerprint, CachedState state) {
        FileOutputStream stream = null;
        try {
            Properties values = new Properties();
            values.setProperty("fastFingerprint", fastKey);
            values.setProperty("fingerprint", fingerprint);
            if (state.capacityBuild() != null) values.setProperty("ntpCapacityBuildId", state.capacityBuild());
            state.dex().members().forEach((key, member) -> values.setProperty("member." + key, member.encode()));
            state.dex().failures().forEach((key, error) -> values.setProperty("error." + key, error));
            state.themeAttrs().forEach((role, id) -> values.setProperty("theme." + role, Integer.toHexString(id)));
            stream = cache.startWrite(); values.store(stream, "Chrome host bindings; no browsing or script data"); cache.finishWrite(stream);
        } catch (IOException error) { if (stream != null) cache.failWrite(stream); }
    }
}
