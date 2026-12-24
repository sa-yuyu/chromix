package io.github.chromix.adblock;

import io.github.chromix.host.NativeDevToolsBridge;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockScriptletsTest {
    @Test public void pageRestoreRequiresProgramsAndOptInWithoutChangingOrdinaryAttach() {
        int ordinary = NativeDevToolsBridge.FLAG_ENABLE_FETCH | NativeDevToolsBridge.FLAG_ATTACH_WORKERS;
        assertEquals(ordinary, AdBlockSession.inheritanceFlags(false, true));
        assertEquals(ordinary, AdBlockSession.inheritanceFlags(true, false));
        assertEquals(ordinary | NativeDevToolsBridge.FLAG_PAGE_RESTORE, AdBlockSession.inheritanceFlags(true, true));
    }

    @Test public void unchangedOrEmptyScriptletProgramsReuseExistingRegistrations() throws Exception {
        JSONObject enabledA = new JSONObject().put("enabled", true).put("disabledSites", new JSONArray());
        JSONObject enabledB = new JSONObject().put("enabled", true).put("disabledSites", new JSONArray().put("example.com"));
        JSONObject disabled = new JSONObject().put("enabled", false);
        String sigA = AdBlockScriptlets.configSignature(enabledA);
        String sigB = AdBlockScriptlets.configSignature(enabledB);
        String sigDisabled = AdBlockScriptlets.configSignature(disabled);

        assertFalse(AdBlockScriptlets.canReuseRegistrations(false, "", "", sigA, "", "", sigA, 0));
        assertTrue(AdBlockScriptlets.canReuseRegistrations(true, "", "", sigA, "", "", sigA, 0));
        assertTrue(AdBlockScriptlets.canReuseRegistrations(true, "", "", sigA, "", "", sigDisabled, 0));
        assertFalse(AdBlockScriptlets.canReuseRegistrations(true, "", "", sigA, "", "", sigA, 1));
        assertTrue(AdBlockScriptlets.canReuseRegistrations(true, "m()", "", sigA, "m()", "", sigA, 1));
        assertFalse(AdBlockScriptlets.canReuseRegistrations(true, "m()", "", sigA, "m()", "", sigB, 1));
        assertFalse(AdBlockScriptlets.canReuseRegistrations(true, "m()", "", sigA, "n()", "", sigA, 1));
        assertFalse(AdBlockScriptlets.canReuseRegistrations(true, "m()", "", sigA, "m()", "", sigA, 0));
    }
    @Test public void navigationCanWaitAcrossTheFirstRetryButNotSubsequentBackoff() {
        AdBlockService.StartupRetry initial = AdBlockService.StartupRetry.AVAILABLE;
        assertSame(initial, initial.finish());
        assertFalse(initial.canWait(false, 900L));
        assertTrue(initial.canWait(true, 900L));
        AdBlockService.StartupRetry pending = AdBlockService.StartupRetry.PENDING;
        assertTrue(pending.canWait(false, 999L));
        assertTrue(pending.canWait(false, 1001L));
        assertFalse(pending.canWait(false, 4000L));
        assertFalse(pending.finish().canWait(true, 1100L));
        assertFalse(pending.finish().canWait(false, 1100L));
    }

    @Test public void delayedStartupWakeCannotResumeAStoppedOrReplacedTab() {
        var wake = new AdBlockConnections.StartupWake();
        var resumed = new java.util.ArrayList<String>();
        Runnable old = wake.arm(() -> resumed.add("stopped"));
        wake.cancel();
        old.run();
        Runnable first = wake.arm(() -> resumed.add("replaced"));
        Runnable second = wake.arm(() -> resumed.add("current"));
        old.run();
        first.run();
        assertTrue(resumed.isEmpty());
        second.run();
        second.run();
        assertEquals(List.of("current"), resumed);
    }

    @Test public void startupWakeCanScheduleNextAttemptWithoutLosingItsTimeout() {
        var wake = new AdBlockConnections.StartupWake();
        var resumed = new java.util.ArrayList<String>();
        var delayed = new java.util.ArrayList<Runnable>();
        Runnable signal = wake.arm(() -> {
            resumed.add("signal");
            delayed.add(wake.arm(() -> resumed.add("timeout")));
        });
        signal.run();
        signal.run();
        delayed.get(0).run();
        assertEquals(List.of("signal", "timeout"), resumed);
    }

    @Test public void startupUnavailableGetsBoundedQuietRetriesOnlyBeforeConnection() {
        assertEquals(100L, AdBlockService.quietStartupRetryMs(true, false, false, 900L));
        assertEquals(500L, AdBlockService.quietStartupRetryMs(true, false, true, 1_999L));
        assertEquals(-1L, AdBlockService.quietStartupRetryMs(true, false, true, 2_000L));
        assertEquals(100L, AdBlockService.quietStartupRetryMs(true, false, false, 14_999L));
        assertEquals(-1L, AdBlockService.quietStartupRetryMs(true, false, false, 15_000L));
        assertEquals(-1L, AdBlockService.quietStartupRetryMs(true, true, false, 900L));
        assertEquals(-1L, AdBlockService.quietStartupRetryMs(false, false, false, 900L));
    }

    @Test public void reconnectBackoffStepsUpAndPreservesStartupFastPath() {
        assertEquals(500L, AdBlockService.reconnectDelayMs(1, 5_000L, true, false));
        assertEquals(500L, AdBlockService.reconnectDelayMs(3, 14_999L, true, false));
        assertEquals(5000L, AdBlockService.reconnectDelayMs(3, 15_000L, true, false));
        assertEquals(300L, AdBlockService.reconnectDelayMs(1, 5_000L, false, false));
        assertEquals(1500L, AdBlockService.reconnectDelayMs(2, 5_000L, false, false));
        assertEquals(5000L, AdBlockService.reconnectDelayMs(3, 5_000L, false, false));
        assertEquals(5000L, AdBlockService.reconnectDelayMs(8, 20_000L, false, false));
    }

    @Test public void establishedConnectionRetriesOnceThenBacksOffUntilStable() {
        assertEquals(0L, AdBlockService.reconnectDelayMs(1, 5_000L, false, true));
        assertEquals(1500L, AdBlockService.reconnectDelayMs(2, 5_000L, false, true));
        assertEquals(5000L, AdBlockService.reconnectDelayMs(3, 20_000L, false, true));
        assertEquals(2, AdBlockService.nextDisconnectStreak(1, 1000, 10_999));
        assertEquals(1, AdBlockService.nextDisconnectStreak(3, 1000, 11_000));
        assertEquals(3, AdBlockService.nextDisconnectStreak(3, 0, 20_000));
    }

    @Test public void partialWorldsRequireRefreshButFrameOnlyRulesCanBeSynced() {
        Set<String> expected = Set.of("adblock:MAIN", "adblock:ISOLATED", "adblock:frame:b.test");
        assertFalse(AdBlockScriptlets.completeWorlds(expected, Set.of("adblock:ISOLATED")));
        assertFalse(AdBlockScriptlets.completeWorlds(expected, Set.of("adblock:MAIN", "adblock:frame:b.test")));
        assertTrue(AdBlockScriptlets.completeWorlds(expected, Set.of("adblock:MAIN", "adblock:ISOLATED")));
        assertTrue(AdBlockScriptlets.completeWorlds(Set.of("adblock:frame:b.test"), Set.of()));
    }

    @Test public void inheritedSpecsKeepOnlyNativeIdsAndSelectMissingFrameSpecsFindsNewHosts() {
        Map<String, NativeDevToolsBridge.ScriptSpec> parentSpecs = new LinkedHashMap<>();
        NativeDevToolsBridge.ScriptSpec mainSpec = new NativeDevToolsBridge.ScriptSpec("adblock:MAIN", "/*main*/", "");
        NativeDevToolsBridge.ScriptSpec sameSpec = new NativeDevToolsBridge.ScriptSpec("adblock:frame:a.test", "/*a*/", "");
        NativeDevToolsBridge.ScriptSpec crossSpec = new NativeDevToolsBridge.ScriptSpec("adblock:frame:localhost", "/*localhost*/", "");
        parentSpecs.put(mainSpec.key, mainSpec);
        parentSpecs.put(sameSpec.key, sameSpec);
        parentSpecs.put(crossSpec.key, crossSpec);

        Map<String, NativeDevToolsBridge.ScriptSpec> filtered = AdBlockScriptlets.filterInheritedSpecs(
                parentSpecs, Map.of("adblock:MAIN", "id-1", "adblock:frame:localhost", ""));
        assertEquals(Set.of("adblock:MAIN"), filtered.keySet());

        // Missing frame specs skip activeMainHost when mainMatchesReady=true and skip already-known hosts.
        Map<String, NativeDevToolsBridge.ScriptSpec> missing = AdBlockScriptlets.selectMissingFrameSpecs(
                parentSpecs, true, "127.0.0.1", Set.of("a.test"), 64);
        assertEquals(Set.of("adblock:frame:localhost"), missing.keySet());

        // Frame spec matching activeMainHost is kept if the child's own main script is not ready for that host.
        Map<String, NativeDevToolsBridge.ScriptSpec> unreadyMissing = AdBlockScriptlets.selectMissingFrameSpecs(
                Map.of(crossSpec.key, crossSpec), false, "LocalHost", Set.of(), 64);
        assertEquals(Set.of("adblock:frame:localhost"), unreadyMissing.keySet());

        // Respects max frame registration cap.
        Map<String, NativeDevToolsBridge.ScriptSpec> capped = AdBlockScriptlets.selectMissingFrameSpecs(
                parentSpecs, true, "127.0.0.1", Set.of("other.test"), 1);
        assertTrue(capped.isEmpty());
    }

    @Test
    public void frameRequiresConfirmedRegistrationBeforeReleasingConcurrentNavigation() {
        CompletableFuture<Void> pending = new CompletableFuture<>();
        assertFalse(AdBlockScriptlets.frameRegistered(null, true));
        assertFalse(AdBlockScriptlets.frameRegistered(pending, true));
        pending.complete(null);
        assertFalse(AdBlockScriptlets.frameRegistered(pending, false));
        assertTrue(AdBlockScriptlets.frameRegistered(pending, true));
        CompletableFuture<Void> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException());
        assertFalse(AdBlockScriptlets.frameRegistered(failed, true));
    }
}
