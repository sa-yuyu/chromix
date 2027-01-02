// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import io.github.chromix.script.ScriptEarlyRuntime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.Test;
import static org.junit.Assert.*;

public final class NativeDevToolsBridgeTest {

    @Test public void nativeHooksAcceptOnlyKnownArm64BrowserHosts() {
        for (String host : List.of("com.android.chrome", "com.chrome.beta", "com.chrome.dev")) {
            assertTrue(ChromeHostResolver.supportsNativeHooks(host, true));
            assertFalse(ChromeHostResolver.supportsNativeHooks(host, false));
        }
        assertFalse(ChromeHostResolver.supportsNativeHooks("com.chrome.beta:renderer", true));
        assertFalse(ChromeHostResolver.supportsNativeHooks("org.example.browser", true));
        assertFalse(ChromeHostResolver.supportsNativeHooks(null, true));
    }

    @Test public void rootOperationsWithoutNativeLibraryLeaveBridgeInactive() {
        assertFalse(NativeDevToolsBridge.isActive());
        assertFalse(NativeDevToolsBridge.isPreparing());
        assertNull(NativeDevToolsBridge.takeInherited("child-session-1"));

        List<NativeDevToolsBridge.ScriptSpec> specs = List.of(
                new NativeDevToolsBridge.ScriptSpec("__anchor__", "/*cp:test*/console.debug('ok')", "ChromeUserscripts-document"),
                new NativeDevToolsBridge.ScriptSpec("announce-1", "console.log('emoji:\uD83D\uDE80')", "")
        );
        NativeDevToolsBridge.updateRoot("secret-1", specs);
        NativeDevToolsBridge.removeRoot("secret-1");
        assertFalse(NativeDevToolsBridge.isActive());
        assertFalse(NativeDevToolsBridge.isPreparing());
        assertFalse(NativeDevToolsBridge.downloadInstalled());
        assertFalse(NativeDevToolsBridge.beginRestore());
        assertFalse(NativeDevToolsBridge.restoreHeld(true));
        assertEquals(0L, NativeDevToolsBridge.holdDownload());
        assertFalse(NativeDevToolsBridge.finishDownload(1L, true));
        assertNotNull(NativeDevToolsBridge.downloadStatus());
        assertNotNull(NativeDevToolsBridge.restoreStatus());
    }

    @Test public void applyInheritedPopulatesTargetAndIntegratesWithReleaseTargets() {
        ScriptEarlyRuntime.Target child = new ScriptEarlyRuntime.Target("child-1", "");
        assertFalse(ScriptEarlyRuntime.applyInherited(child, null));
        assertFalse(child.nativelyInherited);

        Map<String, String> inherited = new LinkedHashMap<>();
        inherited.put("__anchor__", "1");
        inherited.put("announce-a", "3");
        inherited.put("announce-b", "4");

        assertTrue(ScriptEarlyRuntime.applyInherited(child, inherited));
        assertTrue(child.nativelyInherited);
        assertEquals("1", child.anchorRegistration);
        assertEquals(Map.of("announce-a", "3", "announce-b", "4"), child.registrations);

        List<String> removedIds = new ArrayList<>();
        ScriptEarlyRuntime.releaseTargets(List.of(child), "wake", (session, method, arguments) -> {
            assertEquals("child-1", session);
            if ("Page.removeScriptToEvaluateOnNewDocument".equals(method)) {
                removedIds.add(String.valueOf(arguments.get("identifier")));
            }
            return CompletableFuture.completedFuture(null);
        }).join();
        assertEquals(List.of("3", "4", "1"), removedIds);
    }

    @Test public void restoreStatusHelpersAcceptOnlyDynamicRestoreStates() {
        assertFalse(NativeDevToolsBridge.isRestorePrepared("prepared"));
        assertTrue(NativeDevToolsBridge.isRestorePrepared("prepared_dynamic"));
        assertFalse(NativeDevToolsBridge.isRestorePrepared("installed"));
        assertFalse(NativeDevToolsBridge.isRestorePrepared("installed_dynamic"));
        assertFalse(NativeDevToolsBridge.isRestorePrepared("unverified_build"));
        assertFalse(NativeDevToolsBridge.isRestorePrepared("restore_not_found"));
        assertFalse(NativeDevToolsBridge.isRestorePrepared("restore_ambiguous"));
        assertFalse(NativeDevToolsBridge.isRestorePrepared(null));

        assertFalse(NativeDevToolsBridge.isRestoreInstalled("installed"));
        assertTrue(NativeDevToolsBridge.isRestoreInstalled("installed_dynamic"));
        assertFalse(NativeDevToolsBridge.isRestoreInstalled("prepared"));
        assertFalse(NativeDevToolsBridge.isRestoreInstalled("prepared_dynamic"));
        assertFalse(NativeDevToolsBridge.isRestoreInstalled("unverified_build"));
        assertFalse(NativeDevToolsBridge.isRestoreInstalled("restore_not_found"));
        assertFalse(NativeDevToolsBridge.isRestoreInstalled("restore_ambiguous"));
        assertFalse(NativeDevToolsBridge.isRestoreInstalled(null));
    }

    @Test public void classifyNativeResultMapsStructuredDegradeReasons() {
        assertEquals(NativeDevToolsBridge.DegradeReason.NONE,
                NativeDevToolsBridge.classifyNativeResult("installed"));
        assertEquals(NativeDevToolsBridge.DegradeReason.NONE,
                NativeDevToolsBridge.classifyNativeResult("prepared"));
        assertEquals(NativeDevToolsBridge.DegradeReason.UNVERIFIED_BUILD,
                NativeDevToolsBridge.classifyNativeResult("inheritance_unverified"));
        assertEquals(NativeDevToolsBridge.DegradeReason.UNSUPPORTED_ABI,
                NativeDevToolsBridge.classifyNativeResult("unsupported_abi"));
        assertEquals(NativeDevToolsBridge.DegradeReason.FAILURE,
                NativeDevToolsBridge.classifyNativeResult("locate_failed:inheritance_signature"));
        assertEquals(NativeDevToolsBridge.DegradeReason.FAILURE,
                NativeDevToolsBridge.classifyNativeResult("locate_failed:inheritance_dynamic:session_id"));
        assertEquals(NativeDevToolsBridge.DegradeReason.FAILURE,
                NativeDevToolsBridge.classifyNativeResult("shadow_vtable_failed:mmap:13"));
        assertEquals(NativeDevToolsBridge.DegradeReason.FAILURE,
                NativeDevToolsBridge.classifyNativeResult("libchrome_not_loaded"));
        assertEquals(NativeDevToolsBridge.DegradeReason.FAILURE,
                NativeDevToolsBridge.classifyNativeResult(null));
        assertEquals(NativeDevToolsBridge.DegradeReason.NONE, NativeDevToolsBridge.degradeReason());
    }

    @Test public void prepareStateQueuesAndConsumesSingleRetryWithoutDroppingOrLooping() {
        var state = new NativeDevToolsBridge.PrepareState();
        // Cannot start before library load.
        assertFalse(state.beginOrQueue(null, "com.android.chrome"));
        assertFalse(state.preparing);
        assertFalse(state.retryPending);

        state.loaded = true;
        // First call starts preparation.
        assertTrue(state.beginOrQueue(null, "pkg.first"));
        assertTrue(state.preparing);
        assertFalse(state.retryPending);

        // Concurrent call while preparing queues a single retry with latest arguments.
        assertFalse(state.beginOrQueue(null, "pkg.second"));
        assertFalse(state.beginOrQueue(null, "pkg.latest"));
        assertTrue(state.preparing);
        assertTrue(state.retryPending);

        // Finishing attempt 1 (e.g. libchrome_not_loaded) consumes retry once and keeps preparing=true.
        var retry = state.finishOrConsumeRetry();
        assertNotNull(retry);
        assertEquals("pkg.latest", retry.hostPackage);
        assertTrue(state.preparing);
        assertFalse(state.retryPending);

        // Finishing the retry without another queued call clears preparing and does not loop.
        assertNull(state.finishOrConsumeRetry());
        assertFalse(state.preparing);
        assertFalse(state.retryPending);
    }

    @Test public void prepareStateDropsRetryOnceActiveOrPreparedOnceOrAborted() {
        var prepared = new NativeDevToolsBridge.PrepareState();
        prepared.loaded = true;
        assertTrue(prepared.beginOrQueue(null, "com.android.chrome"));
        assertFalse(prepared.beginOrQueue(null, "com.android.chrome"));
        prepared.preparedOnce = true;
        assertNull(prepared.finishOrConsumeRetry());
        assertFalse(prepared.preparing);
        assertFalse(prepared.retryPending);
        assertFalse(prepared.beginOrQueue(null, "com.android.chrome"));

        var active = new NativeDevToolsBridge.PrepareState();
        active.loaded = true;
        assertTrue(active.beginOrQueue(null, "com.android.chrome"));
        assertFalse(active.beginOrQueue(null, "com.android.chrome"));
        active.active = true;
        assertNull(active.finishOrConsumeRetry());
        assertFalse(active.preparing);
        assertFalse(active.retryPending);

        var aborted = new NativeDevToolsBridge.PrepareState();
        aborted.loaded = true;
        assertTrue(aborted.beginOrQueue(null, "com.android.chrome"));
        assertFalse(aborted.beginOrQueue(null, "com.android.chrome"));
        aborted.abortStart();
        assertFalse(aborted.preparing);
        assertFalse(aborted.retryPending);
        assertNull(aborted.pendingHostPackage);
    }

    @Test public void parseChromeMajorExtractsVerifiedPrefixSafely() {
        assertEquals(159, NativeDevToolsBridge.parseChromeMajor("159.0.8154.112"));
        assertEquals(158, NativeDevToolsBridge.parseChromeMajor("158.0.8127.125"));
        assertEquals(160, NativeDevToolsBridge.parseChromeMajor("160"));
        assertEquals(0, NativeDevToolsBridge.parseChromeMajor(null));
        assertEquals(0, NativeDevToolsBridge.parseChromeMajor(""));
        assertEquals(0, NativeDevToolsBridge.parseChromeMajor(".159"));
        assertEquals(0, NativeDevToolsBridge.parseChromeMajor("159a.0"));
        assertEquals(0, NativeDevToolsBridge.parseChromeMajor("12345.0"));
    }

    @Test public void prepareStatePreservesMajorAndCachePathAcrossQueuedRetry() {
        var state = new NativeDevToolsBridge.PrepareState();
        state.loaded = true;
        assertTrue(state.beginOrQueue(null, "com.android.chrome", 159, "/cache/a"));
        assertFalse(state.beginOrQueue(null, "com.android.chrome", 159, "/cache/b"));
        var retry = state.finishOrConsumeRetry();
        assertNotNull(retry);
        assertEquals(159, retry.chromeMajor);
        assertEquals("/cache/b", retry.cachePath);
    }
}
