// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import io.github.chromix.host.SearchEnginePolicy.Engine;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.immutable.ImmutableClassDef;
import org.jf.dexlib2.immutable.ImmutableField;
import org.jf.dexlib2.immutable.ImmutableMethod;
import org.jf.dexlib2.immutable.ImmutableMethodImplementation;
import org.jf.dexlib2.immutable.ImmutableMethodParameter;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11n;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction22c;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction3rc;
import org.jf.dexlib2.immutable.reference.ImmutableFieldReference;
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public final class ChromeDexSearchEnginesTest {
    @Test public void temporaryEngineRequiresActivePolicyOrValidatedFirstScan() {
        assertTrue(SearchEnginePolicy.switcherReady(true, true, false, true));
        assertTrue(SearchEnginePolicy.switcherReady(false, true, true, true));
        assertFalse(SearchEnginePolicy.switcherReady(false, true, true, false));
        assertFalse(SearchEnginePolicy.switcherReady(false, true, false, true));
        assertFalse(SearchEnginePolicy.switcherReady(false, false, true, true));
    }

    private static final String DIR = "chrome-apks/com.android.chrome/159.0.8154.112/815411204-arm64-v8a";

    private static File resolve(String name) {
        File direct = new File(DIR, name);
        if (direct.isFile()) return direct;
        return new File("..", DIR + "/" + name);
    }

    @Test public void resolvesInlinedSiteSearchAndSessionBasedStatusOnChrome161() throws Exception {
        String path = "build/test-fixtures/com.chrome.beta/161.0.8219.7";
        File dir = new File(path);
        if (!dir.isDirectory()) dir = new File("app", path);
        File base = new File(dir, "base.apk");
        File split = new File(dir, "split_chrome.apk");
        assumeTrue("Local Chrome 161 APK pair missing", base.isFile() && split.isFile());
        var result = ChromeDexIndex.scan(List.of(base, split));
        var members = result.members();
        for (String key : List.of("site_search_flag_key", "site_search_flag_cache",
                "omnibox_input_set_site", "omnibox_site_supplier",
                "omnibox_supplier_value", "omnibox_text_supplier", "omnibox_match_keyword",
                "omnibox_med_provider", "omnibox_provider_profile", "omnibox_provider_contents",
                "omnibox_med_strip_keyword", "status_med_session", "status_session_input",
                "status_med_set_click", "status_med_visibility", "status_icon_drawable_ctor")) {
            assertTrue(key + " " + result.failures().get(key), members.containsKey(key));
        }
        assertFalse(members.containsKey("omnibox_input_get_site"));
        assertFalse(members.containsKey("omnibox_input_user_text"));
        assertEquals(members.get("omnibox_site_supplier").result(), members.get("omnibox_supplier_value").owner());
        assertEquals(members.get("omnibox_text_supplier").result(), members.get("omnibox_supplier_value").owner());
        assertEquals(members.get("omnibox_site_ctor").owner(),
                members.get("omnibox_input_set_site").parameters().get(0));
        assertNotEquals(members.get("omnibox_site_supplier"), members.get("omnibox_text_supplier"));
        assertEquals(List.of(ChromeDexSearchEngines.ON_CLICK, "Z"),
                members.get("status_med_set_click").parameters());
        assertEquals(List.of("Z"), members.get("status_med_visibility").parameters());
    }

    @Test public void resolvesAllSearchEngineKeysAndElfBuildOnChrome159() throws Exception {
        File base = resolve("base.apk");
        File split = resolve("split_chrome.apk");
        assumeTrue("Chrome 159 archive missing", base.isFile() && split.isFile());

        var result = ChromeDexIndex.scan(List.of(base, split));
        StringBuilder missing = new StringBuilder();
        for (String key : ChromeDexSearchEngines.KEYS) {
            if (!result.members().containsKey(key)) {
                missing.append("\n  key ").append(key).append(": ").append(result.failures().get(key));
            }
        }
        for (String key : ChromeDexSearchEngines.JNI_KEYS) {
            if (!result.jniTargets().containsKey(key)) {
                missing.append("\n  jni ").append(key).append(": ").append(result.failures().get(key));
            }
        }
        if (missing.length() > 0) fail("Missing Chrome 159 bindings:" + missing);
        assertEquals(result.members().get("site_search_flag_field").result(),
                result.members().get("site_search_flag_key").owner());
        assertTrue(result.members().get("site_search_flag_cache").isStatic());
        assertEquals("Ljava/util/HashMap;", result.members().get("site_search_flag_cache").result());
        assertEquals(0xbc, result.jniTargets().get("turl_jni_get_all").switchNum());
        assertEquals(0x24, result.jniTargets().get("turl_jni_set_default").switchNum());
        assertEquals(0x53, result.jniTargets().get("turl_jni_is_managed").switchNum());
        assertEquals(0x4e, result.jniTargets().get("site_search_cat_create").switchNum());
        assertEquals(0x5, result.jniTargets().get("site_search_cat_list").switchNum());
        assertEquals(1, result.jniTargets().get("turl_jni_display_url").switchNum());
        assertEquals(2, result.jniTargets().get("turl_jni_add").switchNum());
        assertEquals(0x2d, result.jniTargets().get("turl_jni_remove").switchNum());
        assertEquals(List.of("Landroid/graphics/drawable/Drawable;"),
                result.members().get("preference_icon").parameters());
        assertEquals(ChromeDexSearchEngines.CHROME_BASE_PREF,
                result.members().get("preference_bind").owner());
        assertEquals(1, result.members().get("preference_bind").parameters().size());
        assertEquals("V", result.members().get("preference_bind").result());
        assertEquals("Landroid/view/View;",
                result.members().get("view_holder_item_view").result());
        assertEquals(List.of(ChromeDexIndex.PROFILE, ChromeDexSearchEngines.TURL_SERVICE),
                result.members().get("status_fusebox_enabled").parameters());
        assertEquals("Z", result.members().get("status_fusebox_enabled").result());
        assertTrue(result.members().get("status_fusebox_enabled").isStatic());
        assertEquals(List.of("I"), result.members().get("status_med_update").parameters());
        assertEquals(List.of(ChromeDexSearchEngines.ON_CLICK),
                result.members().get("status_med_set_click").parameters());
        assertEquals(ChromeDexSearchEngines.ON_CLICK,
                result.members().get("status_med_fusebox_click").result());
        assertEquals(result.members().get("status_med_update").owner(),
                result.members().get("status_med_fusebox_click").owner());
        assertEquals("Landroid/widget/ImageView;",
                result.members().get("status_view_icon_image").result());
        assertEquals(ChromeDexSearchEngines.STATUS_VIEW,
                result.members().get("status_view_icon_image").owner());
        assertFalse(result.members().get("status_binder_bind").owner().isEmpty());
        assertEquals(result.members().get("omnibox_show").owner(),
                result.members().get("omnibox_med_strip_keyword").owner());
        assertEquals(ChromeDexIndex.STRING,
                result.members().get("omnibox_med_strip_keyword").result());
        assertEquals(List.of(ChromeDexIndex.STRING),
                result.members().get("omnibox_med_strip_keyword").parameters());
        // Verify cached round-trip encoding of JniTarget.
        for (var entry : result.jniTargets().entrySet()) {
            var decoded = ChromeDexIndex.JniTarget.decode(entry.getValue().encode());
            assertEquals(entry.getValue(), decoded);
        }
        var elf = NtpCapacity.scanAll(base);
        assertFalse("Expected valid siteSearchBuild", elf.siteSearchBuild().isEmpty());
        assertFalse("Expected valid capacityBuild", elf.capacityBuild().isEmpty());
        assertEquals(elf.capacityBuild(), elf.siteSearchBuild());
        assertTrue(NtpCapacity.current(base, elf.siteSearchBuild()));
    }

    @Test public void sortsAndDeduplicatesEnginesWithoutStarterPacks() {
        var sorted = SearchEnginePolicy.sortForBar(List.of(
                new Engine("@tabs", "Tabs", false, false, true, null),
                new Engine("gh", "GitHub", false, false, true, null),
                new Engine("bing.com", "Bing", false, true, false, null),
                new Engine("google.com", "Google", true, true, false, null),
                new Engine("gh", "GitHub Dup", false, false, true, null)
        ));
        assertEquals(List.of("google.com", "bing.com", "gh"),
                sorted.stream().map(Engine::keyword).toList());
    }

    @Test public void picksBuiltInDefaultPreferringGoogle() {
        var custom = new Engine("ddg", "DuckDuckGo", true, false, true, null);
        var bing = new Engine("bing.com", "Bing", false, true, false, null);
        var google = new Engine("google.com", "Google", false, true, false, null);
        var tabs = new Engine("@tabs", "Tabs", false, true, false, null);
        assertEquals("google.com",
                SearchEnginePolicy.pickBuiltInDefault(List.of(tabs, custom, bing, google)).keyword());
        assertEquals("bing.com",
                SearchEnginePolicy.pickBuiltInDefault(List.of(tabs, custom, bing)).keyword());
        assertNull(SearchEnginePolicy.pickBuiltInDefault(List.of(tabs, custom)));
        assertNull(SearchEnginePolicy.pickBuiltInDefault(List.of()));
    }

    @Test public void resolvesRenamedSiteSearchDialogAndRejectsAmbiguity() {
        var turl = new ImmutableClassDef(ChromeDexSearchEngines.TURL, 1, "Ljava/lang/Object;",
                List.of(), null, Set.of(),
                List.of(new ImmutableField(ChromeDexSearchEngines.TURL, "nptr", "J", 2, null, Set.of(), Set.of())),
                List.of(new ImmutableMethod(ChromeDexSearchEngines.TURL, "getNativePtr", List.of(), "J", 1,
                        Set.of(), Set.of(), new ImmutableMethodImplementation(2, List.of(
                                new ImmutableInstruction22c(Opcode.IGET_WIDE, 0, 1,
                                        new ImmutableFieldReference(ChromeDexSearchEngines.TURL, "nptr", "J")),
                                new ImmutableInstruction11x(Opcode.RETURN_WIDE, 0)), List.of(), List.of()))));
        var service = new ImmutableClassDef(ChromeDexSearchEngines.TURL_SERVICE, 1, "Ljava/lang/Object;",
                List.of(), null, Set.of(),
                List.of(new ImmutableField(ChromeDexSearchEngines.TURL_SERVICE, "cptr", "J", 2, null, Set.of(), Set.of())),
                List.of());
        var saveIface = new ImmutableClassDef("Lren/Save;", 0x601, "Ljava/lang/Object;",
                List.of(), null, Set.of(), List.of(), List.of());
        var addImpl = new ImmutableClassDef("Lren/Add;", 1, "Ljava/lang/Object;",
                List.of("Lren/Save;"), null, Set.of(),
                List.of(new ImmutableField("Lren/Add;", "svc", ChromeDexSearchEngines.TURL_SERVICE, 2, null, Set.of(), Set.of())),
                List.of(new ImmutableMethod("Lren/Add;", "go", List.of(
                        new ImmutableMethodParameter(ChromeDexIndex.STRING, Set.of(), null),
                        new ImmutableMethodParameter(ChromeDexIndex.STRING, Set.of(), null),
                        new ImmutableMethodParameter(ChromeDexIndex.STRING, Set.of(), null)),
                        "V", 1, Set.of(), Set.of(), new ImmutableMethodImplementation(10, List.of(
                                new ImmutableInstruction22c(Opcode.IGET_OBJECT, 6, 6,
                                        new ImmutableFieldReference("Lren/Add;", "svc", ChromeDexSearchEngines.TURL_SERVICE)),
                                new ImmutableInstruction22c(Opcode.IGET_WIDE, 1, 6,
                                        new ImmutableFieldReference(ChromeDexSearchEngines.TURL_SERVICE, "cptr", "J")),
                                new ImmutableInstruction11n(Opcode.CONST_4, 0, 5),
                                new ImmutableInstruction3rc(Opcode.INVOKE_STATIC_RANGE, 0, 6,
                                        new ImmutableMethodReference("LJ/N;", "ZJOOO",
                                                List.of("I", "J", "Ljava/lang/Object;", "Ljava/lang/Object;", "Ljava/lang/Object;"),
                                                "Z")),
                                new ImmutableInstruction10x(Opcode.RETURN_VOID)), List.of(), List.of()))));
        var med1 = dialogMediator("Lren/Med;");
        var coord = new ImmutableClassDef("Lren/Coord;", 1, "Ljava/lang/Object;",
                List.of(), null, Set.of(), List.of(),
                List.of(new ImmutableMethod("Lren/Coord;", "open", List.of(
                        new ImmutableMethodParameter("Landroid/view/View;", Set.of(), null),
                        new ImmutableMethodParameter("Lren/Med;", Set.of(), null),
                        new ImmutableMethodParameter("I", Set.of(), null),
                        new ImmutableMethodParameter("I", Set.of(), null)),
                        ChromeDexIndex.PROPERTY, 1, Set.of(), Set.of(), null)));
        var removeCtrl = new ImmutableClassDef("Lren/Remove;", 1, "Ljava/lang/Object;",
                List.of(), null, Set.of(),
                List.of(new ImmutableField("Lren/Remove;", "coord", "Lren/Coord;", 2, null, Set.of(), Set.of()),
                        new ImmutableField("Lren/Remove;", "turl", ChromeDexSearchEngines.TURL, 2, null, Set.of(), Set.of())),
                List.of(new ImmutableMethod("Lren/Remove;", "confirm", List.of(
                        new ImmutableMethodParameter(ChromeDexIndex.PROPERTY, Set.of(), null),
                        new ImmutableMethodParameter("I", Set.of(), null)),
                        "V", 1, Set.of(), Set.of(), new ImmutableMethodImplementation(10, List.of(
                                new ImmutableInstruction22c(Opcode.IGET_OBJECT, 4, 7,
                                        new ImmutableFieldReference("Lren/Remove;", "svc", ChromeDexSearchEngines.TURL_SERVICE)),
                                new ImmutableInstruction22c(Opcode.IGET_WIDE, 1, 4,
                                        new ImmutableFieldReference(ChromeDexSearchEngines.TURL_SERVICE, "cptr", "J")),
                                new ImmutableInstruction11n(Opcode.CONST_4, 0, 6),
                                new ImmutableInstruction35c(Opcode.INVOKE_STATIC, 4, 0, 1, 2, 3, 0,
                                        new ImmutableMethodReference("LJ/N;", "ZJO",
                                                List.of("I", "J", "Ljava/lang/Object;"), "Z")),
                                new ImmutableInstruction10x(Opcode.RETURN_VOID)), List.of(), List.of()))));

        var ok = ChromeDexIndex.scanClasses(List.of(turl, service, saveIface, addImpl, med1, coord, removeCtrl));
        assertEquals("Lren/Med;", ok.members().get("site_search_dialog_init").owner());
        assertEquals("open", ok.members().get("site_search_dialog_build").name());
        assertEquals(7, ok.jniTargets().get("turl_jni_display_url").switchNum());
        assertEquals(5, ok.jniTargets().get("turl_jni_add").switchNum());
        assertEquals(6, ok.jniTargets().get("turl_jni_remove").switchNum());

        var ambiguous = ChromeDexIndex.scanClasses(List.of(turl, service, saveIface, addImpl, med1, dialogMediator("Lren/Med2;"), coord));
        assertFalse(ambiguous.members().containsKey("site_search_dialog_init"));
        assertFalse(ambiguous.jniTargets().containsKey("turl_jni_display_url"));
    }

    public static final class SettingsNavRecorder {
        Class<?> fragmentClass;
        android.os.Bundle args;
        boolean addToBackStack;

        public void startSettings(android.content.Context context, Class<?> fragmentClass,
                android.os.Bundle args, boolean addToBackStack) {
            this.fragmentClass = fragmentClass;
            this.args = args;
            this.addToBackStack = addToBackStack;
        }
    }

    @Test public void openSettingsPassesAddToBackStackTrue() throws Exception {
        SettingsNavRecorder recorder = new SettingsNavRecorder();
        var method = SettingsNavRecorder.class.getMethod("startSettings",
                android.content.Context.class, Class.class, android.os.Bundle.class, boolean.class);
        SearchEnginePolicy.invokeOpenSettings(method, recorder, null, String.class);
        assertEquals(String.class, recorder.fragmentClass);
        assertNull(recorder.args);
        assertTrue(recorder.addToBackStack);
    }

    @Test public void buildsKeywordsResetWhereSafely() {
        assertEquals("starter_pack_id = 0 AND created_by_policy = 0",
                SearchEnginePolicy.buildKeywordsResetWhere(Set.of("id", "starter_pack_id", "created_by_policy")));
        assertEquals("starter_pack_id = 0",
                SearchEnginePolicy.buildKeywordsResetWhere(Set.of("id", "starter_pack_id")));
        assertNull(SearchEnginePolicy.buildKeywordsResetWhere(Set.of("id", "keyword")));
        assertNull(SearchEnginePolicy.buildKeywordsResetWhere(null));
    }

    @Test public void resetsWebDataInTransactionAndSkipsInvalidSchema() {
        List<String> deletedWhere = new ArrayList<>();
        Map<String, String> meta = new LinkedHashMap<>();
        meta.put(SearchEnginePolicy.META_BUILTIN_VERSION, "159");
        meta.put(SearchEnginePolicy.META_BUILTIN_COUNTRY, "CN");
        int[] txCount = new int[1];

        var validOps = new SearchEnginePolicy.WebDataOps() {
            @Override public boolean hasTable(String name) { return "keywords".equals(name) || "meta".equals(name); }
            @Override public Set<String> tableColumns(String table) {
                return Set.of("id", "keyword", "starter_pack_id", "created_by_policy");
            }
            @Override public int deleteKeywords(String whereClause) {
                deletedWhere.add(whereClause);
                return 7;
            }
            @Override public void setMeta(String key, String value) { meta.put(key, value); }
            @Override public void deleteMeta(String key) { meta.remove(key); }
            @Override public void runInTransaction(Runnable work) {
                txCount[0]++;
                work.run();
            }
        };

        assertEquals(7, SearchEnginePolicy.resetWebData(validOps));
        assertEquals(1, txCount[0]);
        assertEquals(List.of("starter_pack_id = 0 AND created_by_policy = 0"), deletedWhere);
        assertEquals("0", meta.get(SearchEnginePolicy.META_BUILTIN_VERSION));
        assertFalse(meta.containsKey(SearchEnginePolicy.META_BUILTIN_COUNTRY));

        int[] invalidTxCount = new int[1];
        var missingMeta = new SearchEnginePolicy.WebDataOps() {
            @Override public boolean hasTable(String name) { return "keywords".equals(name); }
            @Override public Set<String> tableColumns(String table) { return Set.of("starter_pack_id"); }
            @Override public int deleteKeywords(String whereClause) { fail("must not delete"); return 0; }
            @Override public void setMeta(String key, String value) { fail("must not update meta"); }
            @Override public void deleteMeta(String key) { fail("must not delete meta"); }
            @Override public void runInTransaction(Runnable work) { invalidTxCount[0]++; work.run(); }
        };
        assertEquals(-1, SearchEnginePolicy.resetWebData(missingMeta));
        assertEquals(0, invalidTxCount[0]);

        var missingColumn = new SearchEnginePolicy.WebDataOps() {
            @Override public boolean hasTable(String name) { return true; }
            @Override public Set<String> tableColumns(String table) { return Set.of("id", "keyword"); }
            @Override public int deleteKeywords(String whereClause) { fail("must not delete"); return 0; }
            @Override public void setMeta(String key, String value) { fail("must not update meta"); }
            @Override public void deleteMeta(String key) { fail("must not delete meta"); }
            @Override public void runInTransaction(Runnable work) { invalidTxCount[0]++; work.run(); }
        };
        assertEquals(-1, SearchEnginePolicy.resetWebData(missingColumn));
        assertEquals(0, invalidTxCount[0]);
    }

    @Test public void resetDefaultSearchEnginesHandlesManagedPrefRestoreAndFallback() {
        var customDefault = new Engine("crt", "ChromixResetTest", true, false, true, null);
        var otherCustom = new Engine("gh", "GitHub", false, false, true, null);
        var google = new Engine("google.com", "Google", true, true, false, null);
        var bing = new Engine("bing.com", "Bing", false, true, false, null);
        var tabs = new Engine("@tabs", "Tabs", false, false, true, null);

        boolean[] scheduled = new boolean[1];
        var managedBackend = new SearchEnginePolicy.ResetBackend() {
            @Override public boolean isAvailable() { return true; }
            @Override public boolean isManaged() { return true; }
            @Override public List<Engine> visibleEngines() { return List.of(customDefault); }
            @Override public List<Engine> fallbackPrepopulatedEngines() { return List.of(); }
            @Override public boolean clearDefaultPrefs() { fail("must not clear managed prefs"); return false; }
            @Override public Engine currentDefault() { return customDefault; }
            @Override public boolean setDefault(String keyword) { fail("must not set default"); return false; }
            @Override public boolean removeCustom(String keyword) { fail("must not remove"); return false; }
            @Override public Set<String> existingKeywords() { return Set.of("crt"); }
        };
        var managedResult = SearchEnginePolicy.resetDefaultSearchEngines(managedBackend, () -> scheduled[0] = true);
        assertTrue(managedResult.managed());
        assertFalse(managedResult.rebuildScheduled());
        assertFalse(scheduled[0]);

        // Case 2: All built-ins previously deleted; PrefService.clearPref restores fallback Google
        // and removes both the formerly-default custom engine and another custom engine.
        Set<String> remaining = new LinkedHashSet<>(Set.of("crt", "gh", "@tabs"));
        boolean[] prefsCleared = new boolean[1];
        var prefRestoreBackend = new SearchEnginePolicy.ResetBackend() {
            @Override public boolean isAvailable() { return true; }
            @Override public boolean isManaged() { return false; }
            @Override public List<Engine> visibleEngines() {
                return prefsCleared[0] ? List.of(google, otherCustom, tabs) : List.of(customDefault, otherCustom, tabs);
            }
            @Override public List<Engine> fallbackPrepopulatedEngines() { return List.of(); }
            @Override public boolean clearDefaultPrefs() {
                prefsCleared[0] = true;
                remaining.add("google.com");
                return true;
            }
            @Override public Engine currentDefault() { return prefsCleared[0] ? google : customDefault; }
            @Override public boolean setDefault(String keyword) { fail("must not call setDefault when pref clear restored fallback"); return false; }
            @Override public boolean removeCustom(String keyword) { return remaining.remove(keyword); }
            @Override public Set<String> existingKeywords() { return Set.copyOf(remaining); }
        };
        var prefResult = SearchEnginePolicy.resetDefaultSearchEngines(prefRestoreBackend, () -> scheduled[0] = true);
        assertEquals("Google", prefResult.defaultName());
        assertEquals(2, prefResult.removed());
        assertEquals(0, prefResult.failed());
        assertTrue(prefResult.rebuildScheduled());
        assertTrue(scheduled[0]);
        assertEquals(Set.of("google.com", "@tabs"), remaining);

        // Case 3: clearDefaultPrefs returns false; falls back to pickBuiltInDefault + setDefault.
        Set<String> fallbackRemaining = new LinkedHashSet<>(Set.of("crt", "bing.com", "@tabs"));
        List<String> setCalls = new ArrayList<>();
        boolean[] fallbackScheduled = new boolean[1];
        var fallbackBackend = new SearchEnginePolicy.ResetBackend() {
            @Override public boolean isAvailable() { return true; }
            @Override public boolean isManaged() { return false; }
            @Override public List<Engine> visibleEngines() { return List.of(customDefault, bing, tabs); }
            @Override public List<Engine> fallbackPrepopulatedEngines() { return List.of(); }
            @Override public boolean clearDefaultPrefs() { return false; }
            @Override public Engine currentDefault() { return customDefault; }
            @Override public boolean setDefault(String keyword) { setCalls.add(keyword); return true; }
            @Override public boolean removeCustom(String keyword) { return fallbackRemaining.remove(keyword); }
            @Override public Set<String> existingKeywords() { return Set.copyOf(fallbackRemaining); }
        };
        var fallbackResult = SearchEnginePolicy.resetDefaultSearchEngines(fallbackBackend, () -> fallbackScheduled[0] = true);
        assertEquals("Bing", fallbackResult.defaultName());
        assertEquals(List.of("bing.com"), setCalls);
        assertEquals(1, fallbackResult.removed());
        assertEquals(0, fallbackResult.failed());
        assertTrue(fallbackResult.rebuildScheduled());
        assertTrue(fallbackScheduled[0]);
        assertEquals(Set.of("bing.com", "@tabs"), fallbackRemaining);
    }

    private static ImmutableClassDef dialogMediator(String name) {
        return new ImmutableClassDef(name, 1, "Ljava/lang/Object;", List.of(), null, Set.of(),
                List.of(new ImmutableField(name, "svc", ChromeDexSearchEngines.TURL_SERVICE, 2, null, Set.of(), Set.of())),
                List.of(new ImmutableMethod(name, "prep", List.of(
                        new ImmutableMethodParameter(ChromeDexIndex.PROPERTY, Set.of(), null),
                        new ImmutableMethodParameter("Lren/Save;", Set.of(), null),
                        new ImmutableMethodParameter(ChromeDexSearchEngines.TURL, Set.of(), null)),
                        "V", 1, Set.of(), Set.of(), new ImmutableMethodImplementation(8, List.of(
                                new ImmutableInstruction22c(Opcode.IGET_OBJECT, 4, 3,
                                        new ImmutableFieldReference(name, "svc", ChromeDexSearchEngines.TURL_SERVICE)),
                                new ImmutableInstruction22c(Opcode.IGET_WIDE, 4, 4,
                                        new ImmutableFieldReference(ChromeDexSearchEngines.TURL_SERVICE, "cptr", "J")),
                                new ImmutableInstruction22c(Opcode.IGET_WIDE, 0, 7,
                                        new ImmutableFieldReference(ChromeDexSearchEngines.TURL, "nptr", "J")),
                                new ImmutableInstruction11n(Opcode.CONST_4, 2, 7),
                                new ImmutableInstruction35c(Opcode.INVOKE_STATIC, 5, 2, 4, 5, 0, 1,
                                        new ImmutableMethodReference("LJ/N;", "OJJ",
                                                List.of("I", "J", "J"), "Ljava/lang/Object;")),
                                new ImmutableInstruction10x(Opcode.RETURN_VOID)), List.of(), List.of()))));
    }
}
