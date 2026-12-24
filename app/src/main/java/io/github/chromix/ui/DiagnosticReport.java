// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import io.github.chromix.BuildConfig;
import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.script.ChromeFlag;
import io.github.chromix.script.ScriptStore;

import java.util.List;
import java.util.regex.Pattern;

/** One immutable preview. Only fixed diagnostic keys and allowlisted environment values leave the host. */
final class DiagnosticReport {
    private static final Pattern DEVICE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_+ -]{0,63}");
    private static final Pattern VERSION = Pattern.compile("[0-9]{1,9}(?:\\.[0-9]{1,9}){0,4}");
    // HookStatus exposes the framework as part of a display string. Never export the other lines.
    private static final Pattern FRAMEWORK = Pattern.compile(
            "框架：(LSPosed) v?(" + VERSION + ")(?: \\([0-9]{1,9}\\))? · API ([0-9]{1,4})(?:\\n|$)");

    final String text;
    final List<String> lines;

    DiagnosticReport(String environment, ModuleLog log, boolean network, boolean scripts) {
        text = environment + log.diagnosticReport(network, scripts);
        lines = List.of(text.split("\n", -1));
    }

    static String framework(String runtime) {
        var match = FRAMEWORK.matcher(runtime);
        return match.lookingAt() ? match.group(1) + " " + match.group(2) + " API " + match.group(3) : "unknown";
    }

    static String device(String value) {
        return value != null && DEVICE.matcher(value).matches() ? value : "unknown";
    }

    private static String version(String value) {
        return value != null && VERSION.matcher(value).matches() ? value : "unknown";
    }

    private static String chrome(Context app) {
        try {
            var info = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
            return version(info.versionName) + " (" + info.getLongVersionCode() + ")";
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return "unknown";
        }
    }

    // Read only the global engine state on its owner thread. Per-tab reports can include private activity.
    static String adBlock(AdBlockService service) {
        if (service == null) return "unknown";
        if (!service.enabled()) return "off";
        if (service.preparing()) return "preparing";
        return service.ruleCount() >= 0 ? "ready" : "unavailable";
    }

    static String environment(Context app, ScriptStore store, String filter) {
        StringBuilder out = new StringBuilder("# Environment timeMs=").append(System.currentTimeMillis())
                .append("\nDevice=").append(device(Build.MANUFACTURER)).append(' ').append(device(Build.MODEL))
                .append(" Android=").append(version(Build.VERSION.RELEASE)).append(" SDK=").append(Build.VERSION.SDK_INT)
                .append(" ABI=").append(Build.SUPPORTED_ABIS.length == 0 ? "unknown" : device(Build.SUPPORTED_ABIS[0]))
                .append("\nChromix=").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE)
                .append(") build=").append(BuildConfig.DEBUG ? "debug" : "release")
                .append("\nChrome=").append(chrome(app)).append(" bindingsReady=").append(ChromeHostResolver.ready())
                .append("\nFramework=").append(framework(HookStatus.runtimeCore()))
                .append("\n# Native\nDevTools=").append(NativeDevToolsBridge.bridgeState())
                .append(" reason=").append(NativeDevToolsBridge.degradeReason())
                .append(" restoreAvailable=").append(NativeDevToolsBridge.restoreAvailable())
                .append(" serviceCallback=").append(NativeDevToolsBridge.serviceStatus())
                .append(" downloadInstalled=").append(NativeDevToolsBridge.downloadInstalled())
                .append("\nWebRTC=").append(ChromeNetworkPolicy.webRtcState())
                .append(" applied=").append(ChromeNetworkPolicy.webRtcApplied())
                .append(" QUIC=").append(ChromeNetworkPolicy.quicState())
                .append(" applied=").append(ChromeNetworkPolicy.quicApplied())
                .append("\n# Features\nuserscripts=").append(store.allowed("global")).append(" adBlock=").append(filter);
        for (ChromeFlag flag : ChromeFlag.values()) out.append('\n').append(flag.name()).append('=').append(store.chrome(flag));
        HookStatus.check();
        return out.append("\n# Hooks\n").append(hooks(HookStatus.all())).toString();
    }

    static String hooks(List<HookStatus.Entry> entries) {
        StringBuilder out = new StringBuilder();
        for (var entry : entries) {
            out.append(entry.id).append(' ').append(entry.health.name()).append(" checked=").append(entry.checked).append('\n');
        }
        return out.toString();
    }
}
