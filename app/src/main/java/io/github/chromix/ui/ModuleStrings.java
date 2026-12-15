package io.github.chromix.ui;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.LocaleList;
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
    private static LocaleList locales;
    private static ApplicationInfo moduleInfo;

    public static synchronized void initialize(ApplicationInfo info) {
        moduleInfo = info;
        resources = null;
        locales = null;
    }

    static Resources forHost(Context host) {
        // Standalone screens own their resources and never share the injected cache.
        if (BuildConfig.APPLICATION_ID.equals(host.getPackageName())) return host.getResources();
        return forInjectedHost(host);
    }

    private static synchronized Resources forInjectedHost(Context host) {
        var requested = host.getResources().getConfiguration().getLocales();
        if (resources != null && requested.equals(locales)) return resources;
        if (moduleInfo == null || !BuildConfig.APPLICATION_ID.equals(moduleInfo.packageName))
            throw new IllegalStateException("Missing or invalid module ApplicationInfo");
        try {
            // Chrome may not see the package by name. Use the metadata supplied by LSPosed.
            Resources module = host.getPackageManager().getResourcesForApplication(moduleInfo);
            resources = localized(module, requested);
        } catch (PackageManager.NameNotFoundException unavailable) {
            throw new IllegalStateException("Module resources unavailable", unavailable);
        }
        locales = requested;
        return resources;
    }

    @SuppressWarnings("deprecation")
    private static Resources localized(Resources module, LocaleList requested) {
        Configuration config = new Configuration(module.getConfiguration());
        config.setLocales(requested);
        return new Resources(module.getAssets(), module.getDisplayMetrics(), config);
    }
}
