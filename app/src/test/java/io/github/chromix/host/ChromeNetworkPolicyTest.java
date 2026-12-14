package io.github.chromix.host;

import org.junit.After;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public final class ChromeNetworkPolicyTest {
    private static final class FakeBackend implements ChromeNetworkPolicy.Backend {
        List<String> missingWebRtc = List.of();
        List<String> missingQuic = List.of();
        boolean initialized = true;
        Object profile = new Object();
        Object userPrefs = new Object();
        boolean managedReadOnly;
        boolean throwOnProfile;
        boolean throwOnString;
        boolean throwOnBoolean;
        int setStringCalls, setBooleanCalls, clearCalls;
        final Map<String, String> strings = new HashMap<>();
        final Map<String, Boolean> booleans = new HashMap<>();

        @Override public List<String> missingWebRtcBindings() { return missingWebRtc; }
        @Override public List<String> missingQuicBindings() { return missingQuic; }
        @Override public boolean isProfileInitialized() {
            if (throwOnProfile) throw new IllegalStateException("profile crash");
            return initialized;
        }
        @Override public Object regularProfile() { return profile; }
        @Override public Object userPrefs(Object profile) { return userPrefs; }
        @Override public String getString(Object prefs, String key) {
            if (throwOnString) throw new IllegalStateException("string crash");
            return strings.getOrDefault(key, "");
        }
        @Override public void setString(Object prefs, String key, String value) {
            setStringCalls++;
            if (!managedReadOnly) strings.put(key, value);
        }
        @Override public boolean getBoolean(Object prefs, String key) {
            if (throwOnBoolean) throw new IllegalStateException("bool crash");
            return booleans.getOrDefault(key, true);
        }
        @Override public void setBoolean(Object prefs, String key, boolean value) {
            setBooleanCalls++;
            if (!managedReadOnly) booleans.put(key, value);
        }
        @Override public void clearPref(Object prefs, String key) {
            clearCalls++;
            if (!managedReadOnly) {
                strings.remove(key);
                booleans.remove(key);
            }
        }
    }

    @After public void tearDown() {
        ChromeNetworkPolicy.reset();
    }

    @Test public void webRtcAndQuicApplyVerifyAndClearCleanly() {
        FakeBackend backend = new FakeBackend();
        ChromeNetworkPolicy.installBackendForTest(backend);

        // Both off and default -> zero native writes.
        ChromeNetworkPolicy.applyOnUiThread(false, false);
        assertEquals(ChromeNetworkPolicy.State.ACTIVE, ChromeNetworkPolicy.webRtcState());
        assertEquals(ChromeNetworkPolicy.State.ACTIVE, ChromeNetworkPolicy.quicState());
        assertFalse(ChromeNetworkPolicy.webRtcApplied());
        assertFalse(ChromeNetworkPolicy.quicApplied());
        assertEquals(0, backend.setStringCalls);
        assertEquals(0, backend.setBooleanCalls);
        assertEquals(0, backend.clearCalls);
        assertFalse(ChromeNetworkPolicy.quicDisabledInSession());

        // Turn both on -> sets webrtc.ip_handling_policy & net.quic_allowed=false.
        ChromeNetworkPolicy.applyOnUiThread(true, true);
        assertEquals(ChromeNetworkPolicy.State.ACTIVE, ChromeNetworkPolicy.webRtcState());
        assertEquals(ChromeNetworkPolicy.State.ACTIVE, ChromeNetworkPolicy.quicState());
        assertTrue(ChromeNetworkPolicy.webRtcApplied());
        assertTrue(ChromeNetworkPolicy.quicApplied());
        assertEquals(ChromeNetworkPolicy.WEBRTC_DISABLE_NON_PROXIED_UDP,
                backend.strings.get(ChromeNetworkPolicy.WEBRTC_PREF_KEY));
        assertEquals(Boolean.FALSE, backend.booleans.get(ChromeNetworkPolicy.QUIC_PREF_KEY));
        assertEquals(1, backend.setStringCalls);
        assertEquals(1, backend.setBooleanCalls);
        assertTrue(ChromeNetworkPolicy.quicDisabledInSession());
        assertEquals("已生效 · 停用或卸载模块前请先关闭此开关", ChromeNetworkPolicy.webRtcSummary(true));
        assertEquals("已生效 · 停用或卸载模块前请先关闭此开关", ChromeNetworkPolicy.quicSummary(true));
        assertTrue(ChromeNetworkPolicy.runtimeStatus().contains("disable_non_proxied_udp"));
        assertTrue(ChromeNetworkPolicy.runtimeStatus().contains("net.quic_allowed=false"));

        // Re-applying is idempotent.
        ChromeNetworkPolicy.applyOnUiThread(true, true);
        assertEquals(1, backend.setStringCalls);
        assertEquals(1, backend.setBooleanCalls);

        // Turn both off -> clears both prefs; QUIC summary notes restart required to re-enable.
        ChromeNetworkPolicy.applyOnUiThread(false, false);
        assertFalse(ChromeNetworkPolicy.webRtcApplied());
        assertFalse(ChromeNetworkPolicy.quicApplied());
        assertEquals(2, backend.clearCalls);
        assertFalse(backend.strings.containsKey(ChromeNetworkPolicy.WEBRTC_PREF_KEY));
        assertFalse(backend.booleans.containsKey(ChromeNetworkPolicy.QUIC_PREF_KEY));
        assertTrue(ChromeNetworkPolicy.quicSummary(false).contains("重启 Chrome"));
    }

    @Test public void pendingProfileTransitionsBothPoliciesToActiveOnceReady() {
        FakeBackend backend = new FakeBackend();
        backend.initialized = false;
        ChromeNetworkPolicy.installBackendForTest(backend);

        ChromeNetworkPolicy.applyOnUiThread(true, true);
        assertEquals(ChromeNetworkPolicy.State.PENDING, ChromeNetworkPolicy.webRtcState());
        assertEquals(ChromeNetworkPolicy.State.PENDING, ChromeNetworkPolicy.quicState());

        backend.initialized = true;
        ChromeNetworkPolicy.applyOnUiThread(true, true);
        assertEquals(ChromeNetworkPolicy.State.ACTIVE, ChromeNetworkPolicy.webRtcState());
        assertEquals(ChromeNetworkPolicy.State.ACTIVE, ChromeNetworkPolicy.quicState());
    }

    @Test public void managedPolicyMismatchAndFailuresIsolateCleanly() {
        FakeBackend backend = new FakeBackend();
        backend.managedReadOnly = true;
        backend.strings.put(ChromeNetworkPolicy.WEBRTC_PREF_KEY, "default");
        backend.booleans.put(ChromeNetworkPolicy.QUIC_PREF_KEY, true);
        ChromeNetworkPolicy.installBackendForTest(backend);

        ChromeNetworkPolicy.applyOnUiThread(true, true);
        assertEquals(ChromeNetworkPolicy.State.UNAVAILABLE, ChromeNetworkPolicy.webRtcState());
        assertEquals(ChromeNetworkPolicy.State.UNAVAILABLE, ChromeNetworkPolicy.quicState());
        assertTrue(ChromeNetworkPolicy.webRtcSummary(true).contains("不可用"));
        assertTrue(ChromeNetworkPolicy.quicSummary(true).contains("不可用"));

        // Failure on QUIC boolean does not break WebRTC string policy.
        backend.managedReadOnly = false;
        backend.throwOnBoolean = true;
        ChromeNetworkPolicy.applyOnUiThread(true, true);
        assertEquals(ChromeNetworkPolicy.State.ACTIVE, ChromeNetworkPolicy.webRtcState());
        assertEquals(ChromeNetworkPolicy.State.UNAVAILABLE, ChromeNetworkPolicy.quicState());

        backend.throwOnBoolean = false;
        backend.throwOnProfile = true;
        ChromeNetworkPolicy.applyOnUiThread(true, true);
        assertEquals(ChromeNetworkPolicy.State.UNAVAILABLE, ChromeNetworkPolicy.webRtcState());
        assertEquals(ChromeNetworkPolicy.State.UNAVAILABLE, ChromeNetworkPolicy.quicState());
    }
}
