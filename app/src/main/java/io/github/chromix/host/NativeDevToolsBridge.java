// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import io.github.chromix.core.CdpServiceCoordinator;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ReloadWorkers;
import android.annotation.SuppressLint;
import android.content.pm.ApplicationInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * Browser-process native bridge for synchronous OOPIF DevToolsSession preload inheritance.
 * Inheritance uses shadow relative vtables. Optional inline hooks are validated independently.
 * Fails closed and degrades cleanly to pure-CDP behavior on unsupported Chrome builds or JVM tests.
 */
public final class NativeDevToolsBridge {
    private static final String TAG = "ChromixDevTools";
    private static final String LIB_NAME = "libchromix_devtools.so";

    public enum State { UNINITIALIZED, PREPARING, ACTIVE, DEGRADED }

    /** Structured reason explaining why the native DevTools bridge is degraded. */
    public enum DegradeReason { NONE, UNVERIFIED_BUILD, UNSUPPORTED_ABI, MISSING_ARM64_LIBRARY, FAILURE }

    static final class RetryRequest {
        final ApplicationInfo moduleInfo;
        final String hostPackage;
        final int chromeMajor;
        final String cachePath;
        RetryRequest(ApplicationInfo moduleInfo, String hostPackage, int chromeMajor, String cachePath) {
            this.moduleInfo = moduleInfo;
            this.hostPackage = hostPackage;
            this.chromeMajor = chromeMajor;
            this.cachePath = cachePath;
        }
    }

    static final class PrepareState {
        volatile boolean loaded;
        volatile boolean active;
        volatile boolean preparing;
        volatile boolean preparedOnce;
        boolean retryPending;
        ApplicationInfo pendingModuleInfo;
        String pendingHostPackage;
        int pendingChromeMajor;
        String pendingCachePath;

        boolean beginOrQueue(ApplicationInfo moduleInfo, String hostPackage) {
            return beginOrQueue(moduleInfo, hostPackage, 0, null);
        }

        synchronized boolean beginOrQueue(ApplicationInfo moduleInfo, String hostPackage,
                                          int chromeMajor, String cachePath) {
            // Once libchrome.so has been resolved, avoid re-scanning or rechecking patched inline entries.
            if (!loaded || active || preparedOnce) return false;
            if (preparing) {
                retryPending = true;
                pendingModuleInfo = moduleInfo;
                pendingHostPackage = hostPackage;
                pendingChromeMajor = chromeMajor;
                pendingCachePath = cachePath;
                return false;
            }
            retryPending = false;
            pendingModuleInfo = null;
            pendingHostPackage = null;
            pendingChromeMajor = 0;
            pendingCachePath = null;
            preparing = true;
            return true;
        }

        synchronized RetryRequest finishOrConsumeRetry() {
            if (retryPending && loaded && !active && !preparedOnce) {
                RetryRequest retry = new RetryRequest(
                        pendingModuleInfo, pendingHostPackage, pendingChromeMajor, pendingCachePath);
                retryPending = false;
                pendingModuleInfo = null;
                pendingHostPackage = null;
                pendingChromeMajor = 0;
                pendingCachePath = null;
                // Keep preparing = true across the handoff so waiters observe a single cycle.
                return retry;
            }
            retryPending = false;
            pendingModuleInfo = null;
            pendingHostPackage = null;
            pendingChromeMajor = 0;
            pendingCachePath = null;
            preparing = false;
            return null;
        }

        synchronized void abortStart() {
            retryPending = false;
            pendingModuleInfo = null;
            pendingHostPackage = null;
            pendingChromeMajor = 0;
            pendingCachePath = null;
            preparing = false;
        }
    }

    public static int parseChromeMajor(String versionName) {
        if (versionName == null || versionName.isEmpty()) return 0;
        int dot = versionName.indexOf('.');
        String head = dot >= 0 ? versionName.substring(0, dot) : versionName;
        if (head.isEmpty() || head.length() > 4) return 0;
        int value = 0;
        for (int i = 0; i < head.length(); i++) {
            char c = head.charAt(i);
            if (c < '0' || c > '9') return 0;
            value = value * 10 + (c - '0');
        }
        return value;
    }

    private static final PrepareState prepareState = new PrepareState();
    private static volatile String downloadState = "not_prepared";
    private static volatile String restoreState = "not_prepared";
    private static volatile String serviceState = "not_prepared";
    private static volatile Runnable preparedListener;
    private static volatile boolean degraded;
    private static volatile DegradeReason degradeReason = DegradeReason.NONE;
    private static volatile String state = "未初始化";
    private static volatile ModuleLog moduleLog;
    private static volatile BooleanSupplier serviceNeeded = () -> false;

    public static void watchServiceAtStartup(BooleanSupplier needed) { serviceNeeded = needed; }

    // JNI on Chrome's UI thread. Only signal existing retries. Never open a socket here.
    private static void onServiceStarted() {
        CdpServiceCoordinator.signal();
        Log.i(TAG, "service startup signal");
        ModuleLog log = moduleLog;
        if (log != null) log.mark(-1, "CDP-STARTED", "");
    }

    public static void attachLog(ModuleLog log) { moduleLog = log; }

    private static void logNative(ModuleLog.Level level, String title, String status, String details) {
        ModuleLog target = moduleLog;
        if (target != null) target.nativeEvent(level, title, status, details);
    }

    public static final class ScriptSpec {
        public static final class Chunk {
            public final String blobKey, content;

            private Chunk(String blobKey, String content) {
                this.blobKey = blobKey;
                this.content = content == null ? "" : content;
            }

            public static Chunk inline(String content) { return new Chunk(null, content); }

            public static Chunk shared(String blobKey, String content) {
                if (blobKey == null || blobKey.isEmpty()) return inline(content);
                return new Chunk(blobKey, content);
            }
        }

        public final String key, source, worldName;
        public final List<Chunk> chunks;

        public ScriptSpec(String key, String source, String worldName) {
            this.key = key;
            this.source = source;
            this.worldName = worldName == null ? "" : worldName;
            this.chunks = null;
        }

        public ScriptSpec(String key, List<Chunk> chunks, String worldName) {
            this.key = key;
            this.source = null;
            this.chunks = chunks == null ? List.of() : chunks;
            this.worldName = worldName == null ? "" : worldName;
        }

        public String materialize() {
            if (chunks == null) return source == null ? "" : source;
            int total = 0;
            for (Chunk c : chunks) total += c.content.length();
            StringBuilder out = new StringBuilder(total);
            for (Chunk c : chunks) out.append(c.content);
            return out.toString();
        }
    }

    private NativeDevToolsBridge() {}

    public static boolean isActive() { return prepareState.active; }

    private static volatile boolean downloadRequested;

    public static void setDownloadConfirmation(boolean enabled) {
        downloadRequested = enabled;
        if (!enabled || !"prepared".equals(downloadState)) return;
        if (onUiThread()) activateDownloadIfNeeded();
        else new Handler(Looper.getMainLooper()).post(NativeDevToolsBridge::activateDownloadIfNeeded);
    }

    private static void activateDownloadIfNeeded() {
        if (!downloadRequested || !"prepared".equals(downloadState)) return;
        try { downloadState = nativeActivateDownload(); }
        catch (LinkageError missing) { downloadState = "jni_unavailable"; }
    }

    public static boolean downloadInstalled() { return "installed".equals(downloadState); }

    public static String downloadStatus() { return prepareState.loaded ? downloadState : state; }

    public static String restoreStatus() { return prepareState.loaded ? restoreState : state; }

    public static String serviceStatus() { return serviceState; }

    public static boolean restoreAvailable() {
        return prepareState.loaded && (isRestorePrepared(restoreState) || isRestoreInstalled(restoreState));
    }

    static boolean isRestorePrepared(String status) {
        return "prepared_dynamic".equals(status);
    }

    static boolean isRestoreInstalled(String status) {
        return "installed_dynamic".equals(status);
    }

    public static boolean isPreparing() { return prepareState.preparing; }

    public static void setPreparedListener(Runnable listener) { preparedListener = listener; }

    private static void finishPreparation() {
        RetryRequest retry;
        synchronized (NativeDevToolsBridge.class) {
            retry = prepareState.finishOrConsumeRetry();
            if (retry != null) {
                if (!downloadInstalled() && !"prepared".equals(downloadState)) downloadState = "preparing";
                if (!restoreAvailable()) restoreState = "preparing";
            }
        }
        if (retry != null) {
            startPrepareWorker(retry.hostPackage, retry.chromeMajor, retry.cachePath);
            return;
        }
        Runnable listener = preparedListener;
        if (listener != null) new Handler(Looper.getMainLooper()).post(listener);
    }

    public static State bridgeState() {
        if (prepareState.active) return State.ACTIVE;
        if (prepareState.preparing) return State.PREPARING;
        return degraded ? State.DEGRADED : State.UNINITIALIZED;
    }

    /** Returns the structured degradation cause when the bridge is degraded. */
    public static DegradeReason degradeReason() {
        return prepareState.active || prepareState.preparing ? DegradeReason.NONE : degradeReason;
    }

    static DegradeReason classifyNativeResult(String nativeCode) {
        if ("installed".equals(nativeCode) || "prepared".equals(nativeCode)) return DegradeReason.NONE;
        if ("inheritance_unverified".equals(nativeCode)) return DegradeReason.UNVERIFIED_BUILD;
        if ("unsupported_abi".equals(nativeCode)) return DegradeReason.UNSUPPORTED_ABI;
        return DegradeReason.FAILURE;
    }

    public static String status() {
        if (!prepareState.loaded) return state;
        if ("disabled".equals(state)) return state;
        try { return nativeStatus(); }
        catch (Throwable ignored) { return state; }
    }

    public static synchronized void ensureLoaded(ApplicationInfo moduleInfo) {
        if (prepareState.loaded) return;
        if (moduleInfo == null) {
            state = "模块信息缺失";
            degradeReason = DegradeReason.FAILURE;
            degraded = true;
            return;
        }
        String loadedFrom = tryLoad(moduleInfo);
        if (loadedFrom != null) {
            prepareState.loaded = true;
            degradeReason = DegradeReason.NONE;
            degraded = false;
            state = "原生库已加载";
            Log.i(TAG, "loaded from=" + loadedFrom);
        } else {
            degraded = true;
        }
    }

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    private static String tryLoad(ApplicationInfo info) {
        Throwable last = null;
        try {
            System.loadLibrary("chromix_devtools");
            return "loadLibrary:chromix_devtools";
        } catch (Throwable error) {
            Log.w(TAG, "loadLibrary failed: " + error.getMessage());
        }
        String[] candidates = new String[]{
                info.nativeLibraryDir == null ? null : new File(info.nativeLibraryDir, LIB_NAME).getAbsolutePath(),
                info.sourceDir == null ? null : info.sourceDir + "!/lib/arm64-v8a/" + LIB_NAME
        };
        for (String path : candidates) {
            if (path == null) continue;
            if (!path.contains("!/") && !new File(path).isFile()) continue;
            if (path.contains("!/")) {
                try (java.util.zip.ZipFile apk = new java.util.zip.ZipFile(info.sourceDir)) {
                    if (apk.getEntry("lib/arm64-v8a/" + LIB_NAME) == null) continue;
                } catch (java.io.IOException | SecurityException unavailable) {
                    last = unavailable;
                }
            }
            try {
                System.load(path);
                return path;
            } catch (Throwable error) {
                last = error;
                Log.w(TAG, "System.load(" + path + ") failed: " + error.getMessage());
            }
        }
        state = last == null ? "未找到 arm64 原生库" : "原生库加载失败：" + last.getClass().getSimpleName();
        degradeReason = last == null ? DegradeReason.MISSING_ARM64_LIBRARY : DegradeReason.FAILURE;
        Log.w(TAG, state);
        return null;
    }

    public static void prepareAndActivate(ApplicationInfo moduleInfo, String hostPackage) {
        prepareAndActivate(moduleInfo, hostPackage, 0, null);
    }

    public static void prepareAndActivate(ApplicationInfo moduleInfo, String hostPackage,
                                          int chromeMajor, String cachePath) {
        ensureLoaded(moduleInfo);
        synchronized (NativeDevToolsBridge.class) {
            if (!prepareState.beginOrQueue(moduleInfo, hostPackage, chromeMajor, cachePath)) return;
            if (!downloadInstalled() && !"prepared".equals(downloadState)) downloadState = "preparing";
            if (!restoreAvailable()) restoreState = "preparing";
        }
        startPrepareWorker(hostPackage, chromeMajor, cachePath);
    }

    private static void startPrepareWorker(String hostPackage, int chromeMajor, String cachePath) {
        Thread worker = ReloadWorkers.thread(() -> {
            try {
                boolean watchService = serviceNeeded.getAsBoolean();
                serviceState = watchService ? "preparing" : "disabled";
                String result = nativePrepare(ChromeHostResolver.supportsNativeHooks(hostPackage),
                        chromeMajor, cachePath, watchService);
                state = result;
                restoreState = nativeInlineStatus(false);
                downloadState = nativeInlineStatus(true);
                if (!"libchrome_not_loaded".equals(result) && !"invalid_elf_image".equals(result)) {
                    if (new Handler(Looper.getMainLooper()).post(() -> {
                        // Inline lookup is independent. A later page feature may still need inheritance.
                        prepareState.preparedOnce = !"disabled".equals(result);
                        try {
                            if (watchService) {
                                try { serviceState = nativeWatchService(); }
                                catch (LinkageError missing) { serviceState = "jni_unavailable"; }
                                Log.i(TAG, "service watch=" + serviceState);
                            }
                            activateDownloadIfNeeded();
                            Log.i(TAG, "download=" + downloadState + " restore=" + restoreState);
                            if ("disabled".equals(result)) {
                                degraded = false;
                                degradeReason = DegradeReason.NONE;
                                return;
                            }
                            String activated = nativeActivateOnUiThread();
                            state = activated;
                            boolean isActive = "installed".equals(activated);
                            prepareState.active = isActive;
                            if (isActive && pageDetectionRequested) detectPageField();
                            degradeReason = isActive ? DegradeReason.NONE : classifyNativeResult(activated);
                            degraded = !isActive;
                            Log.i(TAG, "activate=" + activated);
                            HookInstaller.log("NATIVE_DEVTOOLS " + activated);
                            logNative(isActive ? ModuleLog.Level.INFO : ModuleLog.Level.WARN,
                                    "原生 DevTools 桥接", isActive ? "已激活" : "未激活", "状态　" + activated);
                        } catch (Throwable error) {
                            state = "激活异常：" + error.getClass().getSimpleName();
                            degradeReason = DegradeReason.FAILURE;
                            degraded = true;
                            Log.w(TAG, state, error);
                            HookInstaller.log("NATIVE_DEVTOOLS_ERROR " + state);
                            logNative(ModuleLog.Level.ERROR, "原生 DevTools 桥接激活失败", "异常",
                                    ModuleLog.failureDetails(error));
                        } finally {
                            finishPreparation();
                        }
                    })) return;
                    throw new IllegalStateException("UI queue closed");
                }
                if (watchService) serviceState = result;
                degradeReason = classifyNativeResult(result);
                degraded = true;
                Log.w(TAG, "prepare=" + result);
                HookInstaller.log("NATIVE_DEVTOOLS " + result);
                logNative(ModuleLog.Level.WARN, "原生 DevTools 桥接定位", "降级", "结果　" + result);
            } catch (Throwable error) {
                if ("preparing".equals(downloadState)) downloadState = "prepare_failed";
                if ("preparing".equals(restoreState)) restoreState = "prepare_failed";
                if ("preparing".equals(serviceState)) serviceState = "prepare_failed";
                state = "定位异常：" + error.getClass().getSimpleName();
                degradeReason = DegradeReason.FAILURE;
                degraded = true;
                Log.w(TAG, state, error);
                HookInstaller.log("NATIVE_DEVTOOLS_ERROR " + state);
                logNative(ModuleLog.Level.ERROR, "原生 DevTools 桥接定位失败", "异常",
                        ModuleLog.failureDetails(error));
            }
            finishPreparation();
        }, "Chromix-native-devtools");
        worker.setDaemon(true);
        try {
            worker.start();
        } catch (Throwable error) {
            synchronized (NativeDevToolsBridge.class) {
                prepareState.abortStart();
            }
            if ("preparing".equals(downloadState)) downloadState = "prepare_failed";
            if ("preparing".equals(restoreState)) restoreState = "prepare_failed";
            state = "定位异常：" + error.getClass().getSimpleName();
            degradeReason = DegradeReason.FAILURE;
            degraded = true;
            Log.w(TAG, state, error);
            HookInstaller.log("NATIVE_DEVTOOLS_ERROR " + state);
            logNative(ModuleLog.Level.ERROR, "原生 DevTools 桥接定位失败", "异常",
                    ModuleLog.failureDetails(error));
            Runnable listener = preparedListener;
            if (listener != null) new Handler(Looper.getMainLooper()).post(listener);
        }
    }

    private static volatile boolean pageDetectionRequested;

    public static void requestPageDetection() {
        if (pageDetectionRequested) return;
        pageDetectionRequested = true;
        if (isActive()) new Handler(Looper.getMainLooper()).post(NativeDevToolsBridge::detectPageField);
    }

    private static void detectPageField() {
        try { nativeDetectPageField(); }
        catch (LinkageError missing) { Log.w(TAG, "Page field detector unavailable"); }
    }

    public static final int FLAG_ENABLE_FETCH = 1;
    public static final int FLAG_ATTACH_WORKERS = 2;
    public static final int FLAG_PAGE_RESTORE = 4;

    public static void updateRoot(String secret, List<ScriptSpec> scripts) {
        updateRoot(secret, scripts, 0);
    }

    private static final int MAX_KNOWN_BLOBS = 512;
    private static final Set<String> knownBlobs = ConcurrentHashMap.newKeySet();

    public static void updateRoot(String secret, List<ScriptSpec> scripts, int flags) {
        if (!prepareState.loaded || secret == null || secret.isEmpty()) return;
        int n = scripts == null ? 0 : scripts.size();
        String[] keys = new String[n];
        byte[][] worlds = new byte[n][];
        int[] chunkCounts = new int[n];
        int totalChunks = 0;
        for (int i = 0; i < n; i++) {
            ScriptSpec item = scripts.get(i);
            keys[i] = item.key;
            worlds[i] = item.worldName == null ? new byte[0] : item.worldName.getBytes(StandardCharsets.UTF_8);
            int count = item.chunks == null ? 1 : item.chunks.size();
            chunkCounts[i] = count;
            totalChunks += count;
        }
        String[] chunkBlobKeys = new String[totalChunks];
        byte[][] chunkBytes = new byte[totalChunks][];
        Set<String> omittedBlobs = null;
        Set<String> uploadedBlobs = null;
        Set<String> batchEncoded = null;
        int idx = 0;
        for (int i = 0; i < n; i++) {
            ScriptSpec item = scripts.get(i);
            if (item.chunks == null) {
                chunkBytes[idx++] = item.source == null ? new byte[0] : item.source.getBytes(StandardCharsets.UTF_8);
                continue;
            }
            for (ScriptSpec.Chunk chunk : item.chunks) {
                chunkBlobKeys[idx] = chunk.blobKey;
                if (chunk.blobKey == null) {
                    chunkBytes[idx] = chunk.content.getBytes(StandardCharsets.UTF_8);
                } else if (knownBlobs.contains(chunk.blobKey)) {
                    if (omittedBlobs == null) omittedBlobs = new HashSet<>();
                    omittedBlobs.add(chunk.blobKey);
                } else {
                    if (batchEncoded == null) batchEncoded = new HashSet<>();
                    if (batchEncoded.add(chunk.blobKey)) {
                        chunkBytes[idx] = chunk.content.getBytes(StandardCharsets.UTF_8);
                        if (uploadedBlobs == null) uploadedBlobs = new HashSet<>();
                        uploadedBlobs.add(chunk.blobKey);
                    }
                }
                idx++;
            }
        }
        try {
            boolean ok = nativeUpdateRoot(secret, keys, worlds, chunkCounts, chunkBlobKeys, chunkBytes, flags);
            if (!ok && omittedBlobs != null) {
                knownBlobs.removeAll(omittedBlobs);
                Set<String> retryEncoded = new HashSet<>();
                if (batchEncoded != null) retryEncoded.addAll(batchEncoded);
                int rIdx = 0;
                for (int i = 0; i < n; i++) {
                    ScriptSpec item = scripts.get(i);
                    if (item.chunks == null) { rIdx++; continue; }
                    for (ScriptSpec.Chunk chunk : item.chunks) {
                        if (chunk.blobKey != null && chunkBytes[rIdx] == null && retryEncoded.add(chunk.blobKey)) {
                            chunkBytes[rIdx] = chunk.content.getBytes(StandardCharsets.UTF_8);
                            if (uploadedBlobs == null) uploadedBlobs = new HashSet<>();
                            uploadedBlobs.add(chunk.blobKey);
                        }
                        rIdx++;
                    }
                }
                ok = nativeUpdateRoot(secret, keys, worlds, chunkCounts, chunkBlobKeys, chunkBytes, flags);
            }
            if (ok && uploadedBlobs != null && !uploadedBlobs.isEmpty()) {
                if (knownBlobs.size() + uploadedBlobs.size() > MAX_KNOWN_BLOBS) knownBlobs.clear();
                knownBlobs.addAll(uploadedBlobs);
            }
        } catch (Throwable ignored) { }
    }

    public static void removeRoot(String secret) {
        if (!prepareState.loaded || secret == null || secret.isEmpty()) return;
        try { nativeRemoveRoot(secret); }
        catch (Throwable ignored) { }
    }

    public static Map<String, String> takeInherited(String childSessionId) {
        if (!prepareState.loaded || !prepareState.active || childSessionId == null || childSessionId.isEmpty()) return null;
        try {
            String[] flat = nativeTakeInherited(childSessionId);
            if (flat == null || (flat.length & 1) != 0) return null;
            Map<String, String> map = new LinkedHashMap<>();
            for (int i = 0; i + 1 < flat.length; i += 2) {
                if (flat[i] == null || flat[i + 1] == null) return null;
                map.put(flat[i], flat[i + 1]);
            }
            return map;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean onUiThread() {
        return prepareState.loaded && Looper.myLooper() == Looper.getMainLooper();
    }

    public static boolean beginRestore() {
        if (!onUiThread()) return false;
        String current = restoreState;
        boolean installing = isRestorePrepared(current);
        if (!installing && !isRestoreInstalled(current)) return false;
        try {
            boolean armed = nativeBeginRestore();
            if (installing) restoreState = armed ? "installed_dynamic" : "install_failed";
            return armed;
        } catch (LinkageError missing) { restoreState = "jni_unavailable"; return false; }
    }

    public static boolean restoreHeld(boolean release) {
        if (!onUiThread()) return false;
        try { return nativeRestoreHeld(release); }
        catch (LinkageError missing) { restoreState = "jni_unavailable"; return false; }
    }

    public static long holdDownload() {
        if (!onUiThread() || !downloadInstalled()) return 0;
        try { return nativeHoldDownload(); }
        catch (LinkageError missing) { downloadState = "jni_unavailable"; return 0; }
    }

    public static boolean finishDownload(long id, boolean allow) {
        if (id == 0 || !onUiThread()) return false;
        try { return nativeFinishDownload(id, allow); }
        catch (LinkageError missing) { downloadState = "jni_unavailable"; return false; }
    }

    private static native long nativeHoldDownload();
    private static native boolean nativeFinishDownload(long id, boolean allow);
    private static native boolean nativeBeginRestore();
    private static native boolean nativeRestoreHeld(boolean release);
    private static native String nativeInlineStatus(boolean download);
    private static native String nativeActivateDownload();
    private static native String nativePrepare(boolean supportedHost, int chromeMajor, String cachePath, boolean watchService);
    private static native String nativeWatchService();
    private static native String nativeActivateOnUiThread();
    private static native void nativeDetectPageField();
    private static native boolean nativeUpdateRoot(String secret, String[] keys, byte[][] worldsUtf8,
            int[] chunkCounts, String[] chunkBlobKeys, byte[][] chunkBytesUtf8, int flags);
    private static native void nativeRemoveRoot(String secret);
    private static native String[] nativeTakeInherited(String childSessionId);
    private static native String nativeStatus();
}
