package io.github.chromix.ui;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.test.AndroidTestCase;
import io.github.chromix.R;
import io.github.chromix.core.OpenSourceLicenses;
import java.util.Locale;

public final class ModuleStringsDeviceTest extends AndroidTestCase {
    private Context hostWithoutPackageLookup(Locale locale) {
        Configuration configuration = new Configuration();
        configuration.setLocale(locale);
        return new ContextWrapper(getContext().createConfigurationContext(configuration)) {
            @Override public Context createPackageContext(String name, int flags) {
                throw new AssertionError("Unexpected package lookup: " + name);
            }
        };
    }

    @Override protected void tearDown() throws Exception {
        ModuleStrings.initialize(null);
        super.tearDown();
    }

    public void testModuleInfoLoadsStringsWithoutPackageLookupAndFollowsHostLocale() {
        ModuleStrings.initialize(getContext().getApplicationInfo());
        for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH}) {
            Context host = hostWithoutPackageLookup(locale);
            var strings = ModuleStrings.forHost(host);
            assertSame(strings, ModuleStrings.forHost(host));
            assertEquals(locale, strings.getConfiguration().getLocales().get(0));
            for (int id : new int[]{R.string.userscripts, R.string.adblock, R.string.module_settings,
                    R.string.scripts_summary, R.string.adblock_summary, R.string.module_summary}) {
                assertEquals(host.getString(id), strings.getString(id));
            }
        }
    }

    public void testBundledLicensesUseAppResourcesWithoutModuleInfo() throws Exception {
        ModuleStrings.initialize(null);
        var strings = getContext().getResources();
        for (var entry : OpenSourceLicenses.ENTRIES) {
            if (entry.assetFile() == null) continue;
            try (var in = getContext().getAssets().open("licenses/" + entry.assetFile());
                 var scanner = new java.util.Scanner(in, "UTF-8")) {
                String expected = scanner.useDelimiter("\\A").next().trim();
                assertEquals(entry.name(), expected, OpenSourceLicenses.readLicenseText(strings, entry));
            }
        }
    }

    public void testReinitializationRejectsMissingOrWrongInfoEvenAfterCaching() {
        Context host = hostWithoutPackageLookup(Locale.ENGLISH);
        ApplicationInfo wrong = new ApplicationInfo(getContext().getApplicationInfo());
        wrong.packageName = "com.android.chrome";
        for (ApplicationInfo invalid : new ApplicationInfo[]{null, wrong}) {
            ModuleStrings.initialize(getContext().getApplicationInfo());
            assertEquals(host.getString(R.string.module_settings), ModuleStrings.string(host, R.string.module_settings));
            ModuleStrings.initialize(invalid);
            try {
                ModuleStrings.forHost(host);
                fail("Unexpected module info accepted");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("ApplicationInfo"));
            }
        }
    }
}
