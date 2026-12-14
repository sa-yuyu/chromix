package io.github.chromix.ui;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import io.github.chromix.BuildConfig;

final class ModuleStrings {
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

    static synchronized Resources forHost(Context host) {
        var requested = host.getResources().getConfiguration().getLocales();
        if (resources != null && requested.equals(locales)) return resources;
        try {
            Context module = host.createPackageContext(BuildConfig.APPLICATION_ID, 0);
            Configuration config = new Configuration();
            config.setLocales(requested);
            resources = module.createConfigurationContext(config).getResources();
            locales = requested;
            return resources;
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException("Module resources unavailable", e);
        }
    }
}
