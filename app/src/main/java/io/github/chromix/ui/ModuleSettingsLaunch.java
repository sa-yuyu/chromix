// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import io.github.chromix.BuildConfig;
import java.util.Set;

/** Verified one-shot intent contract for launching module settings from the standalone app. */
public final class ModuleSettingsLaunch {
    public static final String EXTRA_ROUTE = "io.github.chromix.OPEN_SETTINGS";
    public static final String EXTRA_CALLER = "io.github.chromix.OPEN_SETTINGS_CALLER";
    public static final String DEFAULT_ROUTE = "module";
    private static final String ACTION_CALLER_TOKEN = "io.github.chromix.SETTINGS_CALLER";
    static final Set<String> ALLOWED_ROUTES = Set.of(
            "module", "hooks", "module_log", "backups",
            "chrome_settings", "script_settings", "scripts", "adblock");

    private ModuleSettingsLaunch() {}

    /**
     * Attaches the route and an immutable PendingIntent caller token to a browser launcher Intent.
     * Removing CATEGORY_LAUNCHER ensures Android delivers onNewIntent/onCreate to a running browser
     * instead of only bringing the existing task forward without the extras.
     */
    public static Intent prepareIntent(Context callerContext, Intent launchIntent, String route) {
        if (callerContext == null || launchIntent == null) return null;
        String resolved = resolveRoute(route);
        launchIntent.removeCategory(Intent.CATEGORY_LAUNCHER);
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        launchIntent.putExtra(EXTRA_ROUTE, resolved);
        Intent tokenIntent = new Intent(ACTION_CALLER_TOKEN).setPackage(callerContext.getPackageName());
        PendingIntent caller = PendingIntent.getBroadcast(
                callerContext, 0, tokenIntent, PendingIntent.FLAG_IMMUTABLE);
        launchIntent.putExtra(EXTRA_CALLER, caller);
        return launchIntent;
    }

    /** Consumes and verifies a launch request from an incoming Intent, returning the route or null. */
    @SuppressWarnings("deprecation")
    public static String consumeVerifiedRoute(Intent intent) {
        if (intent == null || !intent.hasExtra(EXTRA_ROUTE)) return null;
        String route = intent.getStringExtra(EXTRA_ROUTE);
        PendingIntent caller = Build.VERSION.SDK_INT >= 33
                ? intent.getParcelableExtra(EXTRA_CALLER, PendingIntent.class)
                : intent.getParcelableExtra(EXTRA_CALLER);
        intent.removeExtra(EXTRA_ROUTE);
        intent.removeExtra(EXTRA_CALLER);
        String creator = caller == null ? null : caller.getCreatorPackage();
        return verifyRoute(creator, BuildConfig.APPLICATION_ID, route);
    }

    static String resolveRoute(String route) {
        return route != null && ALLOWED_ROUTES.contains(route) ? route : DEFAULT_ROUTE;
    }

    static String verifyRoute(String creatorPackage, String expectedPackage, String route) {
        if (expectedPackage == null || expectedPackage.isEmpty() || !expectedPackage.equals(creatorPackage)) {
            return null;
        }
        return route != null && ALLOWED_ROUTES.contains(route) ? route : null;
    }
}
