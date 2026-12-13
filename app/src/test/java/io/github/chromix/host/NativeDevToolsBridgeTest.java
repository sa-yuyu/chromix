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

    @Test public void restoreStatusHelpersRecognizeVerifiedAndDynamicStates() {
        assertTrue(NativeDevToolsBridge.isRestorePrepared("prepared"));
        assertTrue(NativeDevToolsBridge.isRestorePrepared("prepared_dynamic"));
        assertFalse(NativeDevToolsBridge.isRestorePrepared("installed"));
        assertFalse(NativeDevToolsBridge.isRestorePrepared("installed_dynamic"));
        assertFalse(NativeDevToolsBridge.isRestorePrepared("unverified_build"));
        assertFalse(NativeDevToolsBridge.isRestorePrepared("restore_not_found"));
        assertFalse(NativeDevToolsBridge.isRestorePrepared("restore_ambiguous"));
        assertFalse(NativeDevToolsBridge.isRestorePrepared(null));

        assertTrue(NativeDevToolsBridge.isRestoreInstalled("installed"));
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
                NativeDevToolsBridge.classifyNativeResult("shadow_vtable_failed:mmap:13"));
        assertEquals(NativeDevToolsBridge.DegradeReason.FAILURE,
                NativeDevToolsBridge.classifyNativeResult("libchrome_not_loaded"));
        assertEquals(NativeDevToolsBridge.DegradeReason.FAILURE,
                NativeDevToolsBridge.classifyNativeResult(null));
        assertEquals(NativeDevToolsBridge.DegradeReason.NONE, NativeDevToolsBridge.degradeReason());
    }
}
