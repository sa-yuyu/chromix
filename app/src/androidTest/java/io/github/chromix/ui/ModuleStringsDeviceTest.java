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
            @Override public String getPackageName() {
                return "com.android.chrome";
            }

            @Override public Context createPackageContext(String name, int flags) {
                throw new AssertionError("Unexpected package lookup: " + name);
            }
        };
    }

    @Override protected void tearDown() throws Exception {
        ModuleStrings.initialize(null);
        super.tearDown();
    }

    public void testStandaloneClipboardMessageNeedsNoModuleInfo() {
        ModuleStrings.initialize(null);
        Context app = getContext();
        assertSame(app.getResources(), ModuleStrings.forHost(app));
        assertEquals(app.getString(R.string.clipboard_unavailable),
                ModuleStrings.string(app, R.string.clipboard_unavailable));
    }

    public void testStandaloneResourcesBypassInjectedCacheForSameLocale() {
        Context app = getContext();
        ModuleStrings.initialize(app.getApplicationInfo());
        Context host = hostWithoutPackageLookup(ModuleStrings.locale(app));
        var injected = ModuleStrings.forHost(host);
        assertNotSame(host.getResources(), injected);
        assertSame(app.getResources(), ModuleStrings.forHost(app));
        assertSame(injected, ModuleStrings.forHost(host));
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
