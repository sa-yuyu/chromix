// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import android.content.Context;
import io.github.chromix.script.ChromeFlag;
import io.github.chromix.script.ScriptStore;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Single CommandLine.init hook that merges enabled Chromium feature flags before native startup. */
public final class ChromeCommandLineFeatures {
    static final String NTP_FEATURE = NtpCapacity.FEATURE;
    static final String NTP_SPEC = NtpCapacity.FEATURE + ":" + NtpCapacity.PARAM + "/" + Integer.MAX_VALUE;
    static final String SITE_SEARCH_FEATURE = NtpCapacity.SITE_SEARCH_FEATURE;

    private static volatile boolean ntpExpanded;
    private static volatile boolean siteSearchExpanded;

    private ChromeCommandLineFeatures() {}

    static boolean ntpExpanded() { return ntpExpanded; }
    static boolean siteSearchExpanded() { return siteSearchExpanded; }

    public static void prepare(Context context, ScriptStore store) {
        boolean wantNtp = store.chrome(ChromeFlag.NTP_GRID);
        boolean wantSiteSearch = store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES);
        if (!wantNtp) {
            HookStatus.disabled("ntp_grid");
            HookStatus.disabled("ntp_limit");
        }
        if (!wantSiteSearch) {
            HookStatus.disabled("omnibox_site_search_native");
            HookStatus.disabled("omnibox_site_search_flag");
            HookStatus.disabled("omnibox_engine_bar");
            HookStatus.disabled("omnibox_engine_enter");
            HookStatus.disabled("omnibox_site_search_add");
        } else if (!store.chrome(ChromeFlag.OMNIBOX_ENGINE_BAR)) {
            HookStatus.disabled("omnibox_engine_bar");
            HookStatus.disabled("omnibox_engine_enter");
        }
        NtpGrid.prepareState(wantNtp);
        SearchEnginePolicy.prepareState(wantSiteSearch);
        if (!wantNtp && !wantSiteSearch) {
            ntpExpanded = false;
            siteSearchExpanded = false;
            return;
        }
        boolean supported = ChromeHostResolver.supportsNativeHooks(context.getPackageName());
        boolean canNtp = false;
        boolean canSiteSearch = false;
        boolean awaitingNtp = false;
        boolean awaitingSiteSearch = false;
        if (!supported) {
            if (wantNtp) HookStatus.failed("ntp_limit", new IllegalStateException("Unsupported host or ABI"));
            if (wantSiteSearch) HookStatus.failed("omnibox_site_search_native", new IllegalStateException("Unsupported host or ABI"));
            return;
        }
        if (wantNtp) {
            try {
                canNtp = ChromeHostResolver.shortcutCapacity(context);
                awaitingNtp = !canNtp;
            } catch (Exception | LinkageError failure) {
                HookStatus.failed("ntp_limit", failure);
            }
        }
        if (wantSiteSearch) {
            try {
                canSiteSearch = ChromeHostResolver.siteSearchReady(context);
                awaitingSiteSearch = !canSiteSearch;
            } catch (Exception | LinkageError failure) {
                HookStatus.failed("omnibox_site_search_native", failure);
            }
        }
        NtpGrid.setAwaitingScan(awaitingNtp);
        SearchEnginePolicy.setAwaitingScan(awaitingSiteSearch);
        if (!canNtp && !canSiteSearch) return;

        List<Feature> features = new ArrayList<>(2);
        if (canNtp) features.add(new Feature(NTP_FEATURE, NTP_SPEC));
        if (canSiteSearch) features.add(new Feature(SITE_SEARCH_FEATURE, SITE_SEARCH_FEATURE));
        try {
            Method init = findInit(context.getClassLoader());
            String targetName = init.getDeclaringClass().getName() + "#" + init.getName() + "()";
            HookStatus.Target siteSearchTarget = null;
            if (canSiteSearch && canNtp) {
                HookStatus.attempting("omnibox_site_search_native", targetName);
                siteSearchTarget = HookStatus.target("omnibox_site_search_native", targetName);
                HookStatus.registered(siteSearchTarget, () -> {
                    if (!Modifier.isStatic(init.getModifiers())) throw new IllegalStateException("Changed");
                });
                HookStatus.installed("omnibox_site_search_native");
            }
            HookStatus.Target sharedSiteSearchTarget = siteSearchTarget;
            String hookId = canSiteSearch && !canNtp ? "omnibox_site_search_native" : "ntp_limit";
            HookInstaller.method(init, new HookInstaller.Callback(hookId) {
                @Override protected void beforeCall(HookInstaller.Call call) {
                    String[] input = (String[]) call.args[0];
                    MergeResult result = merge(input, features);
                    ntpExpanded = result.applied().contains(NTP_FEATURE);
                    siteSearchExpanded = result.applied().contains(SITE_SEARCH_FEATURE);
                    if (sharedSiteSearchTarget != null) {
                        HookStatus.completed(sharedSiteSearchTarget, siteSearchExpanded ? null
                                : new IllegalStateException("CommandLine conflict for OmniboxSiteSearch"));
                    }
                    call.args[0] = result.args();
                }
            });
        } catch (Exception | LinkageError failure) {
            if (canNtp) HookStatus.failed("ntp_limit", failure);
            if (canSiteSearch) HookStatus.failed("omnibox_site_search_native", failure);
        }
    }

    private static Method findInit(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> commandLine = Class.forName("org.chromium.base.CommandLine", false, loader);
        Method init = null;
        for (Method method : HostReflection.declaredMethods(commandLine, "")) {
            if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class
                    || !Arrays.equals(method.getParameterTypes(), new Class<?>[]{String[].class})) continue;
            if (init != null) throw new IllegalStateException("Ambiguous command line initialization");
            init = method;
        }
        if (init == null) throw new NoSuchMethodException("CommandLine.init");
        return init;
    }

    record Feature(String name, String spec) {}
    record MergeResult(String[] args, List<String> applied) {}

    static MergeResult merge(String[] input, List<Feature> features) {
        if (features.isEmpty()) return new MergeResult(input, List.of());
        String[] args = input == null || input.length == 0 ? new String[]{""} : input;
        if (args[0] == null) return new MergeResult(input, List.of());
        int enabledIndex = -1;
        String enablePrefix = "--enable-features=";
        String disablePrefix = "--disable-features=";
        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            if (arg == null || arg.equals("--")) return new MergeResult(input, List.of());
            if (arg.startsWith(enablePrefix)) {
                if (enabledIndex >= 0) return new MergeResult(input, List.of());
                enabledIndex = i;
            }
        }
        List<String> specs = new ArrayList<>(features.size());
        List<String> applied = new ArrayList<>(features.size());
        for (Feature feature : features) {
            boolean conflict = false;
            for (int i = 1; i < args.length; i++) {
                String arg = args[i];
                if ((arg.startsWith(enablePrefix) || arg.startsWith(disablePrefix))
                        && containsFeature(arg, feature.name())) {
                    conflict = true;
                    break;
                }
            }
            if (!conflict) {
                specs.add(feature.spec());
                applied.add(feature.name());
            }
        }
        if (specs.isEmpty()) return new MergeResult(input, List.of());
        String joined = String.join(",", specs);
        String[] result = Arrays.copyOf(args, args.length + (enabledIndex < 0 ? 1 : 0));
        if (enabledIndex < 0) result[args.length] = enablePrefix + joined;
        else result[enabledIndex] += (args[enabledIndex].equals(enablePrefix) ? "" : ",") + joined;
        return new MergeResult(result, List.copyOf(applied));
    }

    private static boolean containsFeature(String arg, String name) {
        int eq = arg.indexOf('=');
        if (eq < 0) return false;
        String list = arg.substring(eq + 1);
        int start = 0;
        while (start < list.length()) {
            int comma = list.indexOf(',', start);
            String token = (comma < 0 ? list.substring(start) : list.substring(start, comma)).trim();
            int end = token.indexOf(':');
            String base = end < 0 ? token : token.substring(0, end);
            end = base.indexOf('<');
            base = end < 0 ? base : base.substring(0, end);
            if (base.equals(name)) return true;
            if (comma < 0) break;
            start = comma + 1;
        }
        return false;
    }

    static String[] withCapacity(String[] input) {
        return merge(input, List.of(new Feature(NTP_FEATURE, NTP_SPEC))).args();
    }
}
