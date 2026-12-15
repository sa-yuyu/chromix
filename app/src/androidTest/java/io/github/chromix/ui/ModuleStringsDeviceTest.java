package io.github.chromix.ui;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.test.AndroidTestCase;
import io.github.chromix.BuildConfig;
import io.github.chromix.R;
import java.util.Locale;

public final class ModuleStringsDeviceTest extends AndroidTestCase {
    private int requests;

    private Context hiddenModule(Locale locale) {
        Configuration configuration = new Configuration();
        configuration.setLocale(locale);
        return new ContextWrapper(getContext().createConfigurationContext(configuration)) {
            @Override public Context createPackageContext(String name, int flags)
                    throws PackageManager.NameNotFoundException {
                assertEquals(BuildConfig.APPLICATION_ID, name);
                requests++;
                throw new PackageManager.NameNotFoundException(name);
            }
        };
    }

    @Override protected void tearDown() throws Exception {
        ModuleStrings.initialize(null);
        super.tearDown();
    }

    public void testHiddenPackageUsesInstalledResourcesAndFollowsHostLocale() {
        ModuleStrings.initialize(getContext().getApplicationInfo());
        for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH}) {
            Context host = hiddenModule(locale);
            var strings = ModuleStrings.forHost(host);
            assertSame(strings, ModuleStrings.forHost(host));
            assertEquals(locale, strings.getConfiguration().getLocales().get(0));
            for (int id : new int[]{R.string.userscripts, R.string.adblock, R.string.module_settings,
                    R.string.scripts_summary, R.string.adblock_summary, R.string.module_summary}) {
                assertEquals(host.getString(id), strings.getString(id));
            }
        }
        assertEquals(3, requests);
    }

    public void testWrongPackageCannotSupplyStringsAndNormalLookupStillWorks() {
        ApplicationInfo wrong = new ApplicationInfo(getContext().getApplicationInfo());
        wrong.packageName = "com.android.chrome";
        ModuleStrings.initialize(wrong);
        try {
            ModuleStrings.forHost(hiddenModule(Locale.ENGLISH));
            fail("Unexpected package accepted");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getCause() instanceof PackageManager.NameNotFoundException);
        }
        assertEquals(getContext().getString(R.string.module_settings),
                ModuleStrings.string(getContext(), R.string.module_settings));
    }
}
