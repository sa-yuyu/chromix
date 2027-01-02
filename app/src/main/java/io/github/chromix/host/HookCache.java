// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import android.content.Context;
import android.util.AtomicFile;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ConcurrentHashMap;

/** Hook discovery only. APK bindings and ELF offsets have independent validation and lifetimes. */
public final class HookCache {
    // Class identity includes the loader. Never persist reflective objects or failed split lookups.
    private static final Map<Class<?>, HostReflection.Members> reflection = new ConcurrentHashMap<>();

    static HostReflection.Members members(Class<?> type) {
        return reflection.computeIfAbsent(type, ignored -> new HostReflection.Members());
    }

    private final AtomicFile file;
    final List<File> apks;
    final String fastKey;

    private record Snapshot(File path, String key, long modified, long size, CachedState state) {
        boolean matches(File source, String expected) {
            return key.equals(expected) && path.equals(source)
                    && modified == source.lastModified() && size == source.length();
        }
    }
    private static final AtomicReference<Snapshot> snapshot = new AtomicReference<>();

    private HookCache(Context context) throws Exception {
        file = hostCache(context);
        apks = List.copyOf(hostApks(context));
        fastKey = fastFingerprint(apks);
    }

    static HookCache open(Context context) throws Exception { return new HookCache(context); }

    // Early callers must never wait for the background DEX scan or a cache write.
    CachedState current() {
        File source = file.getBaseFile();
        Snapshot previous = snapshot.get();
        if (previous != null && previous.matches(source, fastKey)) return previous.state();
        long modified = source.lastModified(), size = source.length();
        CachedState state = read(file, "fastFingerprint", fastKey);
        if (state != null && size > 0 && modified == source.lastModified() && size == source.length()) {
            snapshot.compareAndSet(previous, new Snapshot(source, fastKey, modified, size, state));
        }
        return state;
    }

    CachedState byContent(String fingerprint) { return read(file, "fingerprint", fingerprint); }

    void publish(String fingerprint, CachedState state) {
        if (!write(file, fastKey, fingerprint, state)) {
            HookInstaller.log("HOST_CACHE_WRITE_FAILED");
            return;
        }
        File source = file.getBaseFile();
        snapshot.set(new Snapshot(source, fastKey, source.lastModified(), source.length(), state));
    }

    record CachedState(ChromeDexIndex.Result dex, Map<String, Integer> themeAttrs,
                       String capacityBuild, String siteSearchBuild) {
        CachedState(ChromeDexIndex.Result dex, Map<String, Integer> themeAttrs) {
            this(dex, themeAttrs, null, null);
        }
        CachedState(ChromeDexIndex.Result dex, Map<String, Integer> themeAttrs, String capacityBuild) {
            this(dex, themeAttrs, capacityBuild, null);
        }
    }
    public static String nativePath(Context context) {
        try {
            java.io.File dir = context.getCacheDir();
            return dir == null ? null : new java.io.File(dir, "chromix_native_locator_v1.bin").getAbsolutePath();
        } catch (RuntimeException ignored) {
            return null;
        }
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
            Map<String, ChromeDexIndex.JniTarget> jniTargets = new LinkedHashMap<>();
            for (String key : ChromeDexSearchEngines.JNI_KEYS) {
                String encoded = values.getProperty("jni." + key);
                if (encoded != null) jniTargets.put(key, ChromeDexIndex.JniTarget.decode(encoded));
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
            return new CachedState(
                    new ChromeDexIndex.Result(Map.copyOf(members), Map.copyOf(errors), Map.copyOf(jniTargets)),
                    Map.copyOf(theme), values.getProperty("ntpCapacityBuildId"), values.getProperty("siteSearchBuildId"));
        } catch (IOException | RuntimeException error) { return null; }
    }
    static boolean write(AtomicFile cache, String fastKey, String fingerprint, CachedState state) {
        FileOutputStream stream = null;
        try {
            Properties values = new Properties();
            values.setProperty("fastFingerprint", fastKey);
            values.setProperty("fingerprint", fingerprint);
            if (state.capacityBuild() != null) values.setProperty("ntpCapacityBuildId", state.capacityBuild());
            if (state.siteSearchBuild() != null) values.setProperty("siteSearchBuildId", state.siteSearchBuild());
            state.dex().members().forEach((key, member) -> values.setProperty("member." + key, member.encode()));
            state.dex().jniTargets().forEach((key, target) -> values.setProperty("jni." + key, target.encode()));
            state.dex().failures().forEach((key, error) -> values.setProperty("error." + key, error));
            state.themeAttrs().forEach((role, id) -> values.setProperty("theme." + role, Integer.toHexString(id)));
            stream = cache.startWrite(); values.store(stream, "Chrome host bindings; no browsing or script data"); cache.finishWrite(stream);
            snapshot.set(null);
            return true;
        } catch (IOException | RuntimeException error) {
            if (stream != null) cache.failWrite(stream);
            return false;
        }
    }
}
