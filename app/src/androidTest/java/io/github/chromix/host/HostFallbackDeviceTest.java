package io.github.chromix.host;

import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.test.AndroidTestCase;
import android.util.AtomicFile;
import dalvik.system.PathClassLoader;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class HostFallbackDeviceTest extends AndroidTestCase {
    public void testSharedSnapshotTracksReplacementAndDeletion() throws Exception {
        File dir = Files.createTempDirectory(getContext().getCacheDir().toPath(), "hookCache").toFile();
        var context = new ContextWrapper(getContext()) {
            @Override public File getCodeCacheDir() { return dir; }
        };
        var file = new AtomicFile(new File(dir, "chromix-host-bindings.properties"));
        try {
            HookCache cache = HookCache.open(context);
            assertNull(cache.current());
            var state = new HookCache.CachedState(ChromeDexIndex.scanClasses(List.of()), Map.of(), "");
            cache.publish("full", state);
            assertSame(state, HookCache.open(context).current());
            assertEquals(state, cache.byContent("full"));
            assertNull(cache.byContent("other"));
            assertTrue(HookCache.write(file, "other", "full", state));
            assertNull(cache.current());
            cache.publish("full", state);
            file.delete();
            assertNull(cache.current());
        } finally {
            file.delete();
            assertTrue(dir.delete());
        }
    }

    public void testFailedDiscoveryRoundTripsWithBothFingerprints() throws Exception {
        var cache = new AtomicFile(File.createTempFile("bindings", ".properties", getContext().getCacheDir()));
        try {
            var dex = ChromeDexIndex.scanClasses(List.of());
            assertTrue(dex.failures().keySet().containsAll(StartupTabQueue.KEYS));
            var state = new HookCache.CachedState(dex, Map.of());
            HookCache.write(cache, "fast", "full", state);
            assertEquals(state, HookCache.read(cache, "fastFingerprint", "fast"));
            assertEquals(state, HookCache.read(cache, "fingerprint", "full"));
            assertNull(HookCache.read(cache, "fastFingerprint", "other"));
            var matched = new HookCache.CachedState(dex, Map.of(), "0123456789abcdef0123456789abcdef01234567");
            HookCache.write(cache, "fast", "full", matched);
            assertEquals(matched, HookCache.read(cache, "fastFingerprint", "fast"));
            assertNull(HookCache.read(cache, "fastFingerprint", "changed"));
            var incomplete = new HashMap<>(dex.failures());
            incomplete.remove("startup_store");
            HookCache.write(cache, "fast", "full", new HookCache.CachedState(
                    new ChromeDexIndex.Result(dex.members(), incomplete), Map.of()));
            assertNull(HookCache.read(cache, "fastFingerprint", "fast"));
            assertNull(HookCache.read(cache, "fingerprint", "full"));
        } finally {
            cache.delete();
        }
    }

    public void testCachedStartupRequiresCompleteQueueOnlyForHomepageReuse() throws Exception {
        File dir = Files.createTempDirectory(getContext().getCacheDir().toPath(), "startup").toFile();
        var context = new ContextWrapper(getContext()) {
            @Override public File getCodeCacheDir() { return dir; }
        };
        var cache = new AtomicFile(new File(dir, "chromix-host-bindings.properties"));
        try {
            var info = context.getApplicationInfo();
            List<File> apks = new ArrayList<>(List.of(new File(info.sourceDir)));
            if (info.splitSourceDirs != null) for (String split : info.splitSourceDirs) apks.add(new File(split));
            apks.sort(null);
            String fast = HookCache.fastFingerprint(apks);
            var method = new ChromeDexIndex.Member("Ljava/lang/String;", "isEmpty", "Z", List.of(), false);
            var field = new ChromeDexIndex.Member("Landroid/content/pm/ApplicationInfo;", "sourceDir",
                    "Ljava/lang/String;", List.of("@field"), false);
            var members = new HashMap<String, ChromeDexIndex.Member>();
            for (String key : List.of("startup_ntp", "startup_private", "startup_load_state")) members.put(key, method);
            for (String key : List.of("startup_selector", "startup_orchestrator")) members.put(key, field);
            for (String key : StartupTabQueue.KEYS) members.put(key, field);
            var errors = new HashMap<>(ChromeDexIndex.scanClasses(List.of()).failures());
            errors.keySet().removeAll(members.keySet());
            String home = "https://home.test/";
            for (String missing : StartupTabQueue.KEYS) {
                members.remove(missing);
                errors.put(missing, "missing");
                writeStartup(cache, fast, members, errors);
                assertFalse(missing, ChromeHostResolver.startupTarget(context, false, true).supports(true, home));
                assertTrue(ChromeHostResolver.startupTarget(context, false, false).supports(false, home));
                assertTrue(ChromeHostResolver.startupTarget(context, true, false).supports(true, ""));
                members.put(missing, field);
                errors.remove(missing);
            }
            writeStartup(cache, fast, members, errors);
            assertTrue(ChromeHostResolver.startupTarget(context, false, true).supports(true, home));
        } finally {
            cache.delete();
            assertTrue(dir.delete());
        }
    }

    private static void writeStartup(AtomicFile cache, String fast, Map<String, ChromeDexIndex.Member> members,
                                     Map<String, String> errors) {
        HookCache.write(cache, fast, "full", new HookCache.CachedState(
                new ChromeDexIndex.Result(members, errors), Map.of()));
    }

    public void testMissingArm64LibraryIsDistinctFromBrokenLibrary() throws Exception {
        checkLibrary("x86_64", "MISSING_ARM64_LIBRARY");
        checkLibrary("arm64-v8a", "FAILURE");
    }

    private void checkLibrary(String abi, String reason) throws Exception {
        File archive = File.createTempFile("module", ".apk", getContext().getCacheDir());
        try {
            try (var zip = new ZipOutputStream(new FileOutputStream(archive))) {
                zip.putNextEntry(new ZipEntry("lib/" + abi + "/libchromix_devtools.so"));
                zip.write(0);
                zip.closeEntry();
            }
            // Use the installed DEX without its native search path or the process-wide bridge state.
            var loader = new PathClassLoader(getContext().getPackageCodePath(), ClassLoader.getSystemClassLoader().getParent());
            Class<?> bridge = loader.loadClass(NativeDevToolsBridge.class.getName());
            assertSame(loader, bridge.getClassLoader());
            var info = new ApplicationInfo();
            info.sourceDir = archive.getAbsolutePath();
            bridge.getMethod("ensureLoaded", ApplicationInfo.class).invoke(null, info);
            assertEquals("DEGRADED", bridge.getMethod("bridgeState").invoke(null).toString());
            assertEquals(reason, bridge.getMethod("degradeReason").invoke(null).toString());
        } finally {
            assertTrue(archive.delete());
        }
    }
}
