// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import android.content.Context;
import android.os.Build;
import android.os.Process;
import io.github.chromix.core.ChromixPolicy;
import java.lang.reflect.Method;
import java.util.Map;

/** Expose Chrome’s native phone toolbar preference even when its rollout is disabled. */
public final class BottomBarStartup {
    private static final String ID = "bottom_bar_activation";
    private static volatile boolean awaitingCache;

    private BottomBarStartup() {}

    public static boolean awaitingCache() { return awaitingCache; }

    static boolean supportedHost(String host, boolean arm64) {
        return arm64 && ChromixPolicy.PACKAGE.equals(host);
    }

    public static void install(Context context, ClassLoader loader) {
        if (!supportedHost(context.getPackageName(),
                Process.is64Bit() && "arm64-v8a".equals(Build.SUPPORTED_ABIS[0]))) {
            HookStatus.disabled(ID);
            return;
        }
        try {
            // Bind early on cache hits. On a miss the resolver supplies the same
            // validated members on the main thread before releasing startup draw.
            var state = HookCache.open(context).current();
            if (state == null) {
                awaitingCache = true;
                return;
            }
            var members = state.dex().members();
            Method eligible = bind(members, "bottom_bar_eligible", loader);
            Method showToggle = bind(members, "bottom_bar_show_toggle", loader);
            Method tablet = bind(members, "bottom_bar_tablet", loader);
            Method automotive = bind(members, "bottom_bar_automotive", loader);
            installRollout(eligible, showToggle, tablet, automotive);
        } catch (Exception | LinkageError failure) {
            HookStatus.failed(ID, failure);
        }
    }

    public static void onHostReady() {
        if (!awaitingCache) return;
        try {
            installRollout(ChromeHostResolver.require("bottom_bar_eligible"),
                    ChromeHostResolver.require("bottom_bar_show_toggle"),
                    ChromeHostResolver.require("bottom_bar_tablet"),
                    ChromeHostResolver.require("bottom_bar_automotive"));
            awaitingCache = false;
        } catch (Exception | LinkageError failure) {
            HookStatus.failed(ID, failure);
        }
    }

    private static void installRollout(Method eligible, Method showToggle, Method tablet, Method automotive) {
        // Chrome still owns Chrome.BottomBar.Enabled and activity recreation.
        var rollout = new HookInstaller.Callback(ID) {
            @Override protected void afterCall(HookInstaller.Call call) throws Exception {
                if (call.hasThrowable() || !Boolean.FALSE.equals(call.getResult())) return;
                if (supportedPhone(call.args[0], tablet, automotive)) call.setResult(true);
            }
        };
        HookInstaller.group(Map.of(eligible, rollout, showToggle, rollout));
    }

    private static Method bind(Map<String, ChromeDexIndex.Member> members, String key, ClassLoader loader)
            throws ReflectiveOperationException {
        var member = members.get(key);
        if (member == null || !member.isStatic() || !"Z".equals(member.result())) {
            throw new NoSuchMethodException(key);
        }
        return (Method) ChromeHostResolver.bind(member, loader);
    }

    static boolean supportedPhone(Object context, Method tablet, Method automotive)
            throws ReflectiveOperationException {
        return context != null && Boolean.FALSE.equals(tablet.invoke(null, context))
                && Boolean.FALSE.equals(automotive.invoke(null));
    }
}
