// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.function.BooleanSupplier;

/** Evaluate only required services, in preparation order. Each caller owns its deadline. */
public enum NavigationReadiness {
    READY, SCRIPTS_PENDING, FILTER_PENDING;

    public static NavigationReadiness check(boolean scripts, BooleanSupplier scriptsReady,
                                            boolean filter, BooleanSupplier filterReady) {
        return pending(() -> scripts && !scriptsReady.getAsBoolean(), () -> filter && !filterReady.getAsBoolean());
    }

    static NavigationReadiness pending(BooleanSupplier scripts, BooleanSupplier filter) {
        if (scripts.getAsBoolean()) return SCRIPTS_PENDING;
        return filter.getAsBoolean() ? FILTER_PENDING : READY;
    }

    static NavigationReadiness afterWarmup(StartupScriptNavigation.Delegate delegate, Object contents,
                                           boolean early, boolean filter) {
        return check(early, () -> delegate.earlyReady(contents) && !NativeDevToolsBridge.isPreparing(),
                filter, () -> delegate.filterReady(contents));
    }

    // A second auto-attacher during iframe creation can detach the script session.
    boolean shouldWait(BooleanSupplier canWaitForFilter) {
        return this == SCRIPTS_PENDING || (this == FILTER_PENDING && canWaitForFilter.getAsBoolean());
    }
}
