// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import io.github.chromix.R;


import io.github.chromix.core.ModuleLog;
import android.os.Handler;
import android.os.Looper;

import io.github.libxposed.api.XposedInterface.HookHandle;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Applies Chromium-native network preferences directly through Chrome's regular-profile
 * {@code UserPrefs} ({@code PrefService}):
 * <ul>
 *   <li>Disable WebRTC: {@code webrtc.ip_handling_policy = "disable_non_proxied_udp"}
 *       (inherited by incognito tabs immediately; cleared via {@code clearPref} on off).</li>
 *   <li>Disable QUIC: {@code net.quic_allowed = false} (registered by
 *       {@code ProfileNetworkContextService::RegisterProfilePrefs}; calls
 *       {@code SystemNetworkContextManager::DisableQuic()} immediately; cleared on off,
 *       takes effect after restarting Chrome because Chromium's DisableQuic is one-way).</li>
 * </ul>
 */
public final class ChromeNetworkPolicy {
    public static final String WEBRTC_PREF_KEY = "webrtc.ip_handling_policy";
    public static final String WEBRTC_DISABLE_NON_PROXIED_UDP = "disable_non_proxied_udp";
    public static final String QUIC_PREF_KEY = "net.quic_allowed";

    public interface PolicySource {
        boolean webRtcBlocked();
        boolean quicDisabled();
    }

    private static final String PROFILE_MANAGER_CLASS = "org.chromium.chrome.browser.profiles.ProfileManager";
    private static final String PROFILE_CLASS = "org.chromium.chrome.browser.profiles.Profile";

    private static final String[] WEBRTC_BINDINGS = {
            "profile_manager_regular",
            "profile_manager_initialized",
            "user_prefs_get",
            "pref_service_get_string",
            "pref_service_set_string",
            "pref_service_clear"
    };
    private static final String[] QUIC_BINDINGS = {
            "profile_manager_regular",
            "profile_manager_initialized",
            "user_prefs_get",
            "pref_service_get_boolean",
            "pref_service_set_boolean",
            "pref_service_clear"
    };

    public enum State { PREPARING, PENDING, ACTIVE, UNAVAILABLE }

    interface Backend {
        List<String> missingWebRtcBindings();
        List<String> missingQuicBindings();
        boolean isProfileInitialized();
        Object regularProfile();
        Object userPrefs(Object profile);
        String getString(Object prefs, String key);
        void setString(Object prefs, String key, String value);
        boolean getBoolean(Object prefs, String key);
        void setBoolean(Object prefs, String key, boolean value);
        void clearPref(Object prefs, String key);
    }

    private static final Backend DEFAULT_BACKEND = new Backend() {
        @Override public List<String> missingWebRtcBindings() { return missing(WEBRTC_BINDINGS); }
        @Override public List<String> missingQuicBindings() { return missing(QUIC_BINDINGS); }
        @Override public boolean isProfileInitialized() {
            return Boolean.TRUE.equals(ChromeHostResolver.get("profile_manager_initialized", null));
        }
        @Override public Object regularProfile() {
            return ChromeHostResolver.call("profile_manager_regular", null);
        }
        @Override public Object userPrefs(Object profile) {
            return ChromeHostResolver.call("user_prefs_get", null, profile);
        }
        @Override public String getString(Object prefs, String key) {
            return (String) ChromeHostResolver.call("pref_service_get_string", prefs, key);
        }
        @Override public void setString(Object prefs, String key, String value) {
            ChromeHostResolver.call("pref_service_set_string", prefs, key, value);
        }
        @Override public boolean getBoolean(Object prefs, String key) {
            return Boolean.TRUE.equals(ChromeHostResolver.call("pref_service_get_boolean", prefs, key));
        }
        @Override public void setBoolean(Object prefs, String key, boolean value) {
            ChromeHostResolver.call("pref_service_set_boolean", prefs, key, value);
        }
        @Override public void clearPref(Object prefs, String key) {
            ChromeHostResolver.call("pref_service_clear", prefs, key);
        }
    };

    private static List<String> missing(String[] keys) {
        List<String> out = new ArrayList<>();
        for (String key : keys) {
            if (!ChromeHostResolver.has(key)) out.add(key);
        }
        return out;
    }

    private static volatile Backend backend = DEFAULT_BACKEND;
    private static volatile State webRtcState = State.PREPARING;
    private static volatile boolean webRtcApplied;
    private static volatile String webRtcDetail = "";
    private static volatile State quicState = State.PREPARING;
    private static volatile boolean quicApplied;
    private static volatile boolean quicDisabledInSession;
    private static volatile String quicDetail = "";
    private static volatile PolicySource boundStore;
    private static volatile ModuleLog boundLog;
    private static volatile HookHandle profileHook;

    private ChromeNetworkPolicy() { }

    public static State webRtcState() { return webRtcState; }
    public static boolean webRtcApplied() { return webRtcApplied; }
    public static State quicState() { return quicState; }
    public static boolean quicApplied() { return quicApplied; }
    public static boolean quicDisabledInSession() { return quicDisabledInSession; }

    public static String runtimeStatus() {
        String rtc = switch (webRtcState) {
            case PREPARING -> "初始化中";
            case PENDING -> "等待配置文件就绪";
            case ACTIVE -> webRtcApplied ? "已生效（" + WEBRTC_DISABLE_NON_PROXIED_UDP + "）" : "可用（未开启）";
            case UNAVAILABLE -> "不可用" + (webRtcDetail.isEmpty() ? "" : "（" + webRtcDetail + "）");
        };
        String quic = switch (quicState) {
            case PREPARING -> "初始化中";
            case PENDING -> "等待配置文件就绪";
            case ACTIVE -> quicApplied ? "已禁用（net.quic_allowed=false）"
                    : quicDisabledInSession ? "已恢复默认（重启后生效）" : "可用（未开启）";
            case UNAVAILABLE -> "不可用" + (quicDetail.isEmpty() ? "" : "（" + quicDetail + "）");
        };
        return "WebRTC=" + rtc + "；QUIC=" + quic;
    }

    public static final String ENABLED_NOTICE_TOAST = "已写入 Chrome 原生配置，停用或卸载模块前请先关闭此开关";

    public static int summaryResource(boolean webRtc, boolean enabled) {
        State state = webRtc ? webRtcState : quicState;
        if (state == State.UNAVAILABLE) return R.string.unavailable;
        if (!enabled) return webRtc ? R.string.policy_webrtc
                : quicDisabledInSession ? R.string.policy_quic_restored : R.string.policy_quic;
        return state == State.ACTIVE ? R.string.policy_active : R.string.policy_pending;
    }

    public static String webRtcSummary(boolean blocked) {
        if (!blocked) {
            return webRtcState == State.UNAVAILABLE
                    ? "当前 Chrome 版本原生 WebRTC 策略不可用" + (webRtcDetail.isEmpty() ? "" : "（" + webRtcDetail + "）")
                    : "阻止非代理 UDP 泄露真实 IP（覆盖普通与无痕标签页）";
        }
        return switch (webRtcState) {
            case ACTIVE -> "已生效 · 停用或卸载模块前请先关闭此开关";
            case PREPARING, PENDING -> "等待配置就绪 · 停用或卸载模块前请先关闭此开关";
            case UNAVAILABLE -> "原生策略不可用" + (webRtcDetail.isEmpty() ? "" : "：" + webRtcDetail);
        };
    }

    public static String quicSummary(boolean disabled) {
        if (!disabled) {
            if (quicState == State.UNAVAILABLE) {
                return "当前 Chrome 版本原生 QUIC 策略不可用" + (quicDetail.isEmpty() ? "" : "（" + quicDetail + "）");
            }
            return quicDisabledInSession
                    ? "已恢复默认 · 重启 Chrome 后重新启用 QUIC"
                    : "禁用 HTTP/3 (QUIC)，强制使用 TCP 连接";
        }
        return switch (quicState) {
            case ACTIVE -> "已生效 · 停用或卸载模块前请先关闭此开关";
            case PREPARING, PENDING -> "等待配置就绪 · 停用或卸载模块前请先关闭此开关";
            case UNAVAILABLE -> "原生策略不可用" + (quicDetail.isEmpty() ? "" : "：" + quicDetail);
        };
    }

    /** Called on Chrome's UI thread once host DEX bindings are ready. */
    public static void installAndSync(ClassLoader loader, PolicySource store, ModuleLog log) {
        boundStore = store;
        boundLog = log;

        List<String> missingRtc = backend.missingWebRtcBindings();
        List<String> missingQuic = backend.missingQuicBindings();
        if (!missingRtc.isEmpty()) {
            webRtcState = State.UNAVAILABLE;
            webRtcApplied = false;
            webRtcDetail = "缺少原生配置绑定：" + String.join(", ", missingRtc);
            HookInstaller.log("WEBRTC_POLICY mode=unavailable missing=" + missingRtc);
        }
        if (!missingQuic.isEmpty()) {
            quicState = State.UNAVAILABLE;
            quicApplied = false;
            quicDetail = "缺少原生配置绑定：" + String.join(", ", missingQuic);
            HookInstaller.log("QUIC_POLICY mode=unavailable missing=" + missingQuic);
        }

        if (missingRtc.isEmpty() || missingQuic.isEmpty()) {
            boolean profileReady = false;
            try { profileReady = backend.isProfileInitialized(); } catch (Throwable ignored) { }
            if (profileReady) HookStatus.removed("webrtc_profile");
            else installProfileObserver(loader);
        } else {
            HookStatus.removed("webrtc_profile");
        }

        sync(store);
    }

    private static void installProfileObserver(ClassLoader loader) {
        try {
            Class<?> pmClass = Class.forName(PROFILE_MANAGER_CLASS, false, loader);
            Class<?> profileClass = Class.forName(PROFILE_CLASS, false, loader);
            Method onProfileAdded = HostReflection.declaredMethod(pmClass, "onProfileAdded", profileClass);
            profileHook = HookInstaller.method(onProfileAdded, new HookInstaller.Callback("webrtc_profile") {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable()) return;
                    PolicySource store = boundStore;
                    if (store != null) sync(store);
                }
            });
        } catch (Throwable failure) {
            HookStatus.removed("webrtc_profile");
            HookInstaller.log("WEBRTC_PROFILE_HOOK_SKIPPED type=" + failure.getClass().getName());
        }
    }

    public static void sync(PolicySource store) {
        if (store == null) return;
        boundStore = store;
        Looper mainLooper = Looper.getMainLooper();
        if (mainLooper != null && Looper.myLooper() != mainLooper) {
            new Handler(mainLooper).post(() -> applyOnUiThread(store.webRtcBlocked(), store.quicDisabled()));
            return;
        }
        applyOnUiThread(store.webRtcBlocked(), store.quicDisabled());
    }

    public static void syncIfPending(PolicySource store) {
        if ((webRtcState == State.PENDING || quicState == State.PENDING) && store != null) sync(store);
    }

    static synchronized void applyOnUiThread(boolean blockWebRtc, boolean disableQuic) {
        List<String> missingRtc = backend.missingWebRtcBindings();
        List<String> missingQuic = backend.missingQuicBindings();
        if (!missingRtc.isEmpty()) {
            webRtcState = State.UNAVAILABLE;
            webRtcApplied = false;
            webRtcDetail = "缺少原生配置绑定：" + String.join(", ", missingRtc);
        }
        if (!missingQuic.isEmpty()) {
            quicState = State.UNAVAILABLE;
            quicApplied = false;
            quicDetail = "缺少原生配置绑定：" + String.join(", ", missingQuic);
        }
        if (!missingRtc.isEmpty() && !missingQuic.isEmpty()) {
            clearProfileHook();
            return;
        }

        Object prefs;
        try {
            if (!backend.isProfileInitialized()) {
                if (missingRtc.isEmpty()) { webRtcState = State.PENDING; webRtcApplied = false; webRtcDetail = "等待 Chrome 配置文件就绪"; }
                if (missingQuic.isEmpty()) { quicState = State.PENDING; quicApplied = false; quicDetail = "等待 Chrome 配置文件就绪"; }
                return;
            }
            Object profile = backend.regularProfile();
            if (profile == null) {
                if (missingRtc.isEmpty()) { webRtcState = State.PENDING; webRtcApplied = false; webRtcDetail = "等待常规配置文件"; }
                if (missingQuic.isEmpty()) { quicState = State.PENDING; quicApplied = false; quicDetail = "等待常规配置文件"; }
                return;
            }
            prefs = backend.userPrefs(profile);
            if (prefs == null) {
                String reason = "UserPrefs 返回空";
                if (missingRtc.isEmpty()) { webRtcState = State.UNAVAILABLE; webRtcApplied = false; webRtcDetail = reason; }
                if (missingQuic.isEmpty()) { quicState = State.UNAVAILABLE; quicApplied = false; quicDetail = reason; }
                clearProfileHook();
                warn("network_policy_error", "原生网络策略失败", "NETWORK_POLICY mode=unavailable reason=null_prefs", reason);
                return;
            }
        } catch (Throwable failure) {
            String reason = failure.getClass().getSimpleName()
                    + (failure.getMessage() == null ? "" : "：" + failure.getMessage());
            if (missingRtc.isEmpty()) { webRtcState = State.UNAVAILABLE; webRtcApplied = false; webRtcDetail = reason; }
            if (missingQuic.isEmpty()) { quicState = State.UNAVAILABLE; quicApplied = false; quicDetail = reason; }
            clearProfileHook();
            warn("network_policy_error", "原生网络策略异常",
                    "NETWORK_POLICY_FAILED type=" + failure.getClass().getName(), reason);
            return;
        }

        clearProfileHook();
        if (missingRtc.isEmpty()) applyWebRtc(prefs, blockWebRtc);
        if (missingQuic.isEmpty()) applyQuic(prefs, disableQuic);
    }

    private static void applyWebRtc(Object prefs, boolean block) {
        State previous = webRtcState;
        try {
            String current = backend.getString(prefs, WEBRTC_PREF_KEY);
            if (block) {
                if (!WEBRTC_DISABLE_NON_PROXIED_UDP.equals(current)) {
                    backend.setString(prefs, WEBRTC_PREF_KEY, WEBRTC_DISABLE_NON_PROXIED_UDP);
                }
                String verified = backend.getString(prefs, WEBRTC_PREF_KEY);
                if (!WEBRTC_DISABLE_NON_PROXIED_UDP.equals(verified)) {
                    webRtcState = State.UNAVAILABLE;
                    webRtcApplied = false;
                    webRtcDetail = "配置未生效（可能受托管策略限制，当前值：" + (verified == null ? "" : verified) + "）";
                    warn("webrtc_policy_error", "WebRTC 原生策略未生效",
                            "WEBRTC_POLICY mode=unavailable reason=readback_mismatch actual=" + verified, webRtcDetail);
                    return;
                }
                boolean changed = previous != State.ACTIVE || !webRtcApplied;
                webRtcState = State.ACTIVE;
                webRtcApplied = true;
                webRtcDetail = verified;
                if (changed) {
                    HookInstaller.log("WEBRTC_POLICY mode=native blocked=true value=" + verified);
                }
            } else {
                boolean cleared = false;
                if (WEBRTC_DISABLE_NON_PROXIED_UDP.equals(current)) {
                    backend.clearPref(prefs, WEBRTC_PREF_KEY);
                    cleared = true;
                }
                String after = cleared ? backend.getString(prefs, WEBRTC_PREF_KEY) : current;
                boolean changed = previous != State.ACTIVE || webRtcApplied || cleared;
                webRtcState = State.ACTIVE;
                webRtcApplied = false;
                webRtcDetail = "";
                if (changed && cleared) {
                    HookInstaller.log("WEBRTC_POLICY mode=native blocked=false cleared_to=" + (after == null ? "" : after));
                }
            }
        } catch (Throwable failure) {
            webRtcState = State.UNAVAILABLE;
            webRtcApplied = false;
            webRtcDetail = failure.getClass().getSimpleName()
                    + (failure.getMessage() == null ? "" : "：" + failure.getMessage());
            warn("webrtc_policy_error", "WebRTC 原生策略异常",
                    "WEBRTC_POLICY_FAILED type=" + failure.getClass().getName(), webRtcDetail);
        }
    }

    private static void applyQuic(Object prefs, boolean disable) {
        State previous = quicState;
        try {
            boolean currentAllowed = backend.getBoolean(prefs, QUIC_PREF_KEY);
            if (disable) {
                if (currentAllowed) {
                    backend.setBoolean(prefs, QUIC_PREF_KEY, false);
                }
                boolean verifiedAllowed = backend.getBoolean(prefs, QUIC_PREF_KEY);
                if (verifiedAllowed) {
                    quicState = State.UNAVAILABLE;
                    quicApplied = false;
                    quicDetail = "配置未生效（可能受托管策略限制）";
                    warn("quic_policy_error", "QUIC 原生策略未生效",
                            "QUIC_POLICY mode=unavailable reason=readback_mismatch actual=true", quicDetail);
                    return;
                }
                boolean changed = previous != State.ACTIVE || !quicApplied;
                quicState = State.ACTIVE;
                quicApplied = true;
                quicDisabledInSession = true;
                quicDetail = "false";
                if (changed) {
                    HookInstaller.log("QUIC_POLICY mode=native disabled=true allowed=false");
                }
            } else {
                boolean cleared = false;
                if (!currentAllowed) {
                    backend.clearPref(prefs, QUIC_PREF_KEY);
                    cleared = true;
                }
                boolean afterAllowed = cleared ? backend.getBoolean(prefs, QUIC_PREF_KEY) : currentAllowed;
                boolean changed = previous != State.ACTIVE || quicApplied || cleared;
                quicState = State.ACTIVE;
                quicApplied = false;
                quicDetail = "";
                if (changed && cleared) {
                    HookInstaller.log("QUIC_POLICY mode=native disabled=false cleared_allowed=" + afterAllowed);
                }
            }
        } catch (Throwable failure) {
            quicState = State.UNAVAILABLE;
            quicApplied = false;
            quicDetail = failure.getClass().getSimpleName()
                    + (failure.getMessage() == null ? "" : "：" + failure.getMessage());
            warn("quic_policy_error", "QUIC 原生策略异常",
                    "QUIC_POLICY_FAILED type=" + failure.getClass().getName(), quicDetail);
        }
    }

    private static void clearProfileHook() {
        HookHandle handle = profileHook;
        profileHook = null;
        if (handle != null) {
            try { handle.unhook(); } catch (Throwable ignored) { }
            HookStatus.removed("webrtc_profile");
        }
    }

    private static void warn(String key, String title, String logLine, String userReason) {
        HookInstaller.log(logLine);
        ModuleLog log = boundLog;
        if (log != null) {
            log.foldedWarn(ModuleLog.Source.MODULE, key, title, "不可用", userReason);
        }
    }

    static synchronized void reset() {
        profileHook = null;
        boundStore = null;
        boundLog = null;
        backend = DEFAULT_BACKEND;
        webRtcState = State.PREPARING;
        webRtcApplied = false;
        webRtcDetail = "";
        quicState = State.PREPARING;
        quicApplied = false;
        quicDisabledInSession = false;
        quicDetail = "";
    }

    static synchronized void installBackendForTest(Backend testBackend) {
        reset();
        backend = testBackend == null ? DEFAULT_BACKEND : testBackend;
    }
}
