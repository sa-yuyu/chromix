package io.github.chromix.ui;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import io.github.chromix.BuildConfig;

public final class ModuleStrings {
    private ModuleStrings() {}

    static java.util.Locale locale(Context host) {
        var locales = host.getResources().getConfiguration().getLocales();
        return locales.isEmpty() ? java.util.Locale.getDefault() : locales.get(0);
    }

    static String string(Context host, int id) {
        return forHost(host).getString(id);
    }

    private static Resources resources;
    private static android.os.LocaleList locales;
    private static ApplicationInfo moduleInfo;

    public static synchronized void initialize(ApplicationInfo info) {
        moduleInfo = info;
        resources = null;
        locales = null;
    }

    static synchronized Resources forHost(Context host) {
        var requested = host.getResources().getConfiguration().getLocales();
        if (resources != null && requested.equals(locales)) return resources;
        Configuration config = new Configuration();
        config.setLocales(requested);
        try {
            Context module = host.createPackageContext(BuildConfig.APPLICATION_ID, 0);
            resources = module.createConfigurationContext(config).getResources();
        } catch (PackageManager.NameNotFoundException hidden) {
            // Chrome may not see the package by name. LSPosed already supplied the installed APK.
            if (moduleInfo == null || !BuildConfig.APPLICATION_ID.equals(moduleInfo.packageName))
                throw new IllegalStateException("Module resources unavailable", hidden);
            try {
                Resources module = host.getPackageManager().getResourcesForApplication(moduleInfo);
                resources = localized(module, config);
            } catch (PackageManager.NameNotFoundException unavailable) {
                unavailable.addSuppressed(hidden);
                throw new IllegalStateException("Module resources unavailable", unavailable);
            }
        }
        locales = requested;
        return resources;
    }

    @SuppressWarnings("deprecation")
    private static Resources localized(Resources module, Configuration override) {
        Configuration config = new Configuration(module.getConfiguration());
        config.updateFrom(override);
        return new Resources(module.getAssets(), module.getDisplayMetrics(), config);
    }
}
