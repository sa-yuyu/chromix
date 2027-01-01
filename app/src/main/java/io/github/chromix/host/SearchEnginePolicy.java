// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.script.ChromeFlag;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.script.SearchEngineBackup;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Synchronizes OmniboxFeatures.sOmniboxSiteSearch and safely wraps TemplateUrlService. */
public final class SearchEnginePolicy {
    static final String NATIVE_ID = "omnibox_site_search_native";
    static final String FLAG_ID = "omnibox_site_search_flag";
    private static final String SITE_SEARCH_SETTINGS =
            "org.chromium.chrome.browser.search_engines.settings.SiteSearchSettings";
    private static final int CHOICE_MADE_LOCATION_OTHER = 0;
    static final String PREF_DSE_GUID = "default_search_provider.guid";
    static final String PREF_DSE_DATA = "default_search_provider_data.template_url_data";
    static final String PREF_DSE_MIRRORED = "default_search_provider_data.mirrored_template_url_data";
    static final String PREF_DSE_RESET_OCCURRED = "default_search_provider.reset_occurred";
    static final String META_BUILTIN_VERSION = "Builtin Keyword Version";
    static final String META_BUILTIN_COUNTRY = "Builtin Keyword Country";

    private static volatile boolean enabled;
    private static volatile boolean awaitingScan;
    private static volatile boolean active;
    private static HookHandle flagHook;
    private static final AtomicBoolean finalizeResetOnLoad = new AtomicBoolean();

    public record Engine(String keyword, String shortName, boolean isDefault, boolean prepopulated,
                         boolean custom, Object templateUrl) {
        public String displayName() {
            if (shortName != null && !shortName.trim().isEmpty()) return shortName.trim();
            return keyword == null ? "" : keyword.trim();
        }
    }

    public record CustomEngine(String name, String keyword, String url) {}

    public record RestoreSummary(int added, int skipped, int failed, boolean unavailable) {}

    public record ResetResult(String defaultName, int removed, int failed, boolean managed,
                              boolean unavailable, boolean rebuildScheduled) {}

    interface ResetBackend {
        boolean isAvailable();
        boolean isManaged();
        List<Engine> visibleEngines();
        List<Engine> fallbackPrepopulatedEngines();
        boolean clearDefaultPrefs();
        Engine currentDefault();
        boolean setDefault(String keyword);
        boolean removeCustom(String keyword);
        Set<String> existingKeywords();
    }

    interface WebDataOps {
        boolean hasTable(String name);
        Set<String> tableColumns(String table);
        int deleteKeywords(String whereClause);
        void setMeta(String key, String value);
        void deleteMeta(String key);
        void runInTransaction(Runnable work);
    }

    private SearchEnginePolicy() {}

    static void prepareState(boolean wantSiteSearch) {
        enabled = wantSiteSearch;
        if (!wantSiteSearch) {
            awaitingScan = false;
            active = false;
        }
    }

    static void setAwaitingScan(boolean awaiting) {
        awaitingScan = awaiting;
    }

    public static boolean isEnabled() { return enabled; }
    public static boolean isActive() { return active; }

    // Temporary keyword queries use the existing autocomplete controller. They
    // don't need the native site-search settings flag, which is fixed at startup.
    public static boolean switcherReady() {
        return switcherReady(active, enabled, awaitingScan, ChromeHostResolver.siteSearchDetected());
    }

    static boolean switcherReady(boolean active, boolean enabled, boolean awaitingScan, boolean detected) {
        return enabled && (active || (awaitingScan && detected));
    }

    public static void install(ScriptStore store, ClassLoader loader) {
        if (!enabled) {
            active = false;
            return;
        }
        if (awaitingScan && ChromeHostResolver.siteSearchDetected()) {
            HookStatus.restartRequired(NATIVE_ID);
            HookStatus.restartRequired(FLAG_ID);
            active = false;
            return;
        }
        if (!ChromeCommandLineFeatures.siteSearchExpanded()) {
            HookStatus.failed(FLAG_ID, new IllegalStateException("Native OmniboxSiteSearch not configured"));
            active = false;
            return;
        }
        if (flagHook != null) return;
        try {
            Field flagField = ChromeHostResolver.requireField("site_search_flag_field");
            Method isEnabledMethod = ChromeHostResolver.require("site_search_flag_enabled");
            Object instance = flagField.get(null);
            if (instance == null) throw new IllegalStateException("OmniboxSiteSearch flag instance is null");
            flagHook = HookInstaller.method(isEnabledMethod, new HookInstaller.Callback(FLAG_ID) {
                @Override protected void beforeCall(HookInstaller.Call call) {
                    if (call.thisObject == instance && enabled && ChromeCommandLineFeatures.siteSearchExpanded()
                            && store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES)) {
                        call.setResult(true);
                    }
                }
            });
            active = true;
        } catch (Throwable failure) {
            active = false;
            HookStatus.failed(FLAG_ID, failure);
        }
    }

    public static boolean canOpenSettings() {
        if (!active || !ChromeHostResolver.has("settings_navigation")
                || !ChromeHostResolver.has("settings_open")) return false;
        try {
            ClassLoader loader = ChromeHostResolver.require("settings_open").getDeclaringClass().getClassLoader();
            Class.forName(SITE_SEARCH_SETTINGS, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError | RuntimeException ignored) {
            return false;
        }
    }

    public static boolean canOpenSettings(ClassLoader loader) {
        if (!active || loader == null || !ChromeHostResolver.has("settings_navigation")
                || !ChromeHostResolver.has("settings_open")) return false;
        try {
            Class.forName(SITE_SEARCH_SETTINGS, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    static void invokeOpenSettings(Method open, Object nav, Activity activity, Class<?> settingsClass)
            throws ReflectiveOperationException {
        // Always add to the SettingsActivity/MultiColumnSettings back stack; passing false causes
        // Chrome's MultiColumnSettings to popBackStack(entry0, POP_BACK_STACK_INCLUSIVE) and wipe
        // every intermediate Chromix page.
        open.invoke(nav, activity, settingsClass, null, true);
    }

    public static boolean openSettings(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || !active) return false;
        try {
            ClassLoader loader = ChromeHostResolver.require("settings_open").getDeclaringClass().getClassLoader();
            Class<?> settingsClass = Class.forName(SITE_SEARCH_SETTINGS, false, loader);
            Object nav = ChromeHostResolver.call("settings_navigation", null, activity);
            Method open = ChromeHostResolver.require("settings_open");
            // SettingsNavigation.startSettings(Context, Class<? extends Fragment>, Bundle, boolean)
            // Always pass addToBackStack=true so Back returns to the calling Chromix page.
            invokeOpenSettings(open, nav, activity, settingsClass);
            return true;
        } catch (Throwable failure) {
            HookStatus.error(FLAG_ID, failure);
            return false;
        }
    }

    public static Object templateUrlService(Object profile) {
        if (profile == null || !ChromeHostResolver.has("turl_factory_get")) return null;
        try {
            return ChromeHostResolver.call("turl_factory_get", null, profile);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    public static Object regularProfile() {
        if (!ChromeHostResolver.ready()
                || !ChromeHostResolver.has("profile_manager_initialized")
                || !ChromeHostResolver.has("profile_manager_regular")) return null;
        try {
            if (!Boolean.TRUE.equals(ChromeHostResolver.get("profile_manager_initialized", null))) return null;
            Object profile = ChromeHostResolver.call("profile_manager_regular", null);
            if (profile == null || isOffTheRecord(profile)) return null;
            return profile;
        } catch (RuntimeException failure) {
            return null;
        }
    }

    public static Object regularTemplateUrlService() {
        return templateUrlService(regularProfile());
    }

    public static boolean canResetDefault() {
        return active
                && ChromeHostResolver.has("turl_service_native_ptr")
                && ChromeHostResolver.has("turl_jni_remove")
                && (canClearDefaultSearchPrefs() || ChromeHostResolver.has("turl_jni_set_default"))
                && regularTemplateUrlService() != null;
    }

    static boolean canClearDefaultSearchPrefs() {
        return ChromeHostResolver.has("user_prefs_get")
                && ChromeHostResolver.has("pref_service_clear");
    }

    static boolean clearDefaultSearchEnginePrefs(Object profile) {
        if (profile == null || !canClearDefaultSearchPrefs()) return false;
        try {
            Object prefs = ChromeHostResolver.call("user_prefs_get", null, profile);
            if (prefs == null) return false;
            ChromeHostResolver.call("pref_service_clear", prefs, PREF_DSE_GUID);
            ChromeHostResolver.call("pref_service_clear", prefs, PREF_DSE_DATA);
            ChromeHostResolver.call("pref_service_clear", prefs, PREF_DSE_MIRRORED);
            if (ChromeHostResolver.has("pref_service_set_boolean")) {
                ChromeHostResolver.call("pref_service_set_boolean", prefs, PREF_DSE_RESET_OCCURRED, false);
            }
            return true;
        } catch (Throwable failure) {
            return false;
        }
    }

    public static boolean removeCustomEngine(Object service, String keyword) {
        if (service == null || !isLoaded(service) || keyword == null || keyword.isEmpty() || keyword.startsWith("@")
                || !ChromeHostResolver.has("turl_service_native_ptr")
                || !ChromeHostResolver.has("turl_jni_remove")) return false;
        try {
            long servicePtr = ChromeHostResolver.requireField("turl_service_native_ptr").getLong(service);
            if (servicePtr == 0) return false;
            var jni = ChromeHostResolver.requireJni("turl_jni_remove");
            Object result = jni.method().invoke(null, jni.switchNum(), servicePtr, keyword);
            return Boolean.TRUE.equals(result);
        } catch (Throwable failure) {
            return false;
        }
    }

    static Engine pickBuiltInDefault(List<Engine> engines) {
        if (engines == null || engines.isEmpty()) return null;
        Engine firstPrepopulated = null;
        for (Engine engine : engines) {
            if (engine == null || !engine.prepopulated()) continue;
            String kw = engine.keyword() == null ? "" : engine.keyword().trim();
            if (kw.isEmpty() || kw.startsWith("@")) continue;
            if ("google.com".equalsIgnoreCase(kw)) return engine;
            if (firstPrepopulated == null) firstPrepopulated = engine;
        }
        return firstPrepopulated;
    }

    private static boolean isValidPrepopulated(Engine engine) {
        if (engine == null || !engine.prepopulated()) return false;
        String kw = engine.keyword() == null ? "" : engine.keyword().trim();
        return !kw.isEmpty() && !kw.startsWith("@");
    }

    private static void collectCustomKeywords(List<Engine> engines, String keepKeyword,
            Set<String> seen, List<String> out) {
        if (engines == null) return;
        for (Engine engine : engines) {
            if (engine == null || engine.prepopulated()) continue;
            String kw = engine.keyword() == null ? "" : engine.keyword().trim();
            if (kw.isEmpty() || kw.startsWith("@") || kw.equals(keepKeyword) || !seen.add(kw)) continue;
            out.add(kw);
        }
    }

    static ResetResult resetDefaultSearchEngines(ResetBackend backend, Runnable scheduleColdReset) {
        if (backend == null || !backend.isAvailable()) {
            return new ResetResult("", 0, 0, false, true, false);
        }
        if (backend.isManaged()) {
            return new ResetResult("", 0, 0, true, false, false);
        }
        List<Engine> beforeVisible = backend.visibleEngines();
        boolean clearedPrefs = backend.clearDefaultPrefs();
        Engine restored = clearedPrefs ? backend.currentDefault() : null;
        if (!isValidPrepopulated(restored)) {
            Engine target = pickBuiltInDefault(beforeVisible);
            if (target == null) {
                target = pickBuiltInDefault(backend.fallbackPrepopulatedEngines());
            }
            if (target == null) {
                return new ResetResult("", 0, 0, false, true, false);
            }
            if (!backend.setDefault(target.keyword())) {
                return new ResetResult("", 0, 1, false, false, false);
            }
            restored = target;
        }
        String keepKeyword = restored.keyword() == null ? "" : restored.keyword().trim();
        List<String> toRemove = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        collectCustomKeywords(beforeVisible, keepKeyword, seen, toRemove);
        collectCustomKeywords(backend.visibleEngines(), keepKeyword, seen, toRemove);
        int failed = 0;
        List<String> attempted = new ArrayList<>();
        for (String kw : toRemove) {
            if (backend.removeCustom(kw)) {
                attempted.add(kw);
            } else {
                failed++;
            }
        }
        int removed = 0;
        if (!attempted.isEmpty()) {
            Set<String> after = backend.existingKeywords();
            for (String kw : attempted) {
                if (!after.contains(kw)) removed++;
                else failed++;
            }
        }
        boolean scheduled = false;
        if (scheduleColdReset != null) {
            try {
                scheduleColdReset.run();
                scheduled = true;
            } catch (Throwable failure) {
                scheduled = false;
            }
        }
        return new ResetResult(restored.displayName(), removed, failed, false, false, scheduled);
    }

    private static ResetBackend hostResetBackend(Object profile, Object service) {
        return new ResetBackend() {
            @Override public boolean isAvailable() {
                return service != null && isLoaded(service)
                        && ChromeHostResolver.has("turl_service_native_ptr")
                        && ChromeHostResolver.has("turl_jni_remove")
                        && ((profile != null && canClearDefaultSearchPrefs())
                        || ChromeHostResolver.has("turl_jni_set_default"));
            }

            @Override public boolean isManaged() {
                return isDefaultSearchManaged(service);
            }

            @Override public List<Engine> visibleEngines() {
                return loadEngines(service);
            }

            @Override public List<Engine> fallbackPrepopulatedEngines() {
                List<Engine> fallbackCandidates = new ArrayList<>();
                for (Object item : loadAllFallback(service)) {
                    if (item == null || !isPrepopulated(item)) continue;
                    String kw = keyword(item);
                    if (kw == null || kw.isEmpty() || kw.startsWith("@")) continue;
                    fallbackCandidates.add(new Engine(kw, shortName(item), false, true, false, item));
                }
                return fallbackCandidates;
            }

            @Override public boolean clearDefaultPrefs() {
                return clearDefaultSearchEnginePrefs(profile);
            }

            @Override public Engine currentDefault() {
                Object defaultUrl = defaultTemplateUrl(service);
                if (defaultUrl == null) return null;
                String kw = keyword(defaultUrl);
                boolean prep = isPrepopulated(defaultUrl);
                return new Engine(kw, shortName(defaultUrl), true, prep, !prep, defaultUrl);
            }

            @Override public boolean setDefault(String keyword) {
                return setDefaultSearchEngine(service, keyword);
            }

            @Override public boolean removeCustom(String keyword) {
                return removeCustomEngine(service, keyword);
            }

            @Override public Set<String> existingKeywords() {
                return SearchEnginePolicy.existingKeywords(service);
            }
        };
    }

    public static ResetResult resetDefaultSearchEngines(Object service) {
        return resetDefaultSearchEngines(regularProfile(), service, null);
    }

    public static ResetResult resetDefaultSearchEngines(Object profile, Object service, ScriptStore store) {
        Runnable scheduleColdReset = store == null ? null : () -> store.setPendingSearchEngineReset(true);
        return resetDefaultSearchEngines(hostResetBackend(profile, service), scheduleColdReset);
    }

    public static void resetDefaultSearchEnginesWhenLoaded(ScriptStore store, Consumer<ResetResult> onDone) {
        if (onDone == null) return;
        if (!canResetDefault()) {
            onDone.accept(new ResetResult("", 0, 0, false, true, false));
            return;
        }
        Object profile = regularProfile();
        Object service = templateUrlService(profile);
        if (service == null) {
            onDone.accept(new ResetResult("", 0, 0, false, true, false));
            return;
        }
        runWhenLoaded(service, () -> onDone.accept(resetDefaultSearchEngines(profile, service, store)));
    }

    static String buildKeywordsResetWhere(Set<String> columns) {
        if (columns == null || !columns.contains("starter_pack_id")) return null;
        if (columns.contains("created_by_policy")) {
            return "starter_pack_id = 0 AND created_by_policy = 0";
        }
        return "starter_pack_id = 0";
    }

    static int resetWebData(WebDataOps ops) {
        if (ops == null || !ops.hasTable("keywords") || !ops.hasTable("meta")) return -1;
        String where = buildKeywordsResetWhere(ops.tableColumns("keywords"));
        if (where == null) return -1;
        int[] deleted = new int[1];
        ops.runInTransaction(() -> {
            deleted[0] = ops.deleteKeywords(where);
            ops.setMeta(META_BUILTIN_VERSION, "0");
            ops.deleteMeta(META_BUILTIN_COUNTRY);
        });
        return deleted[0];
    }

    static File webDataFile(Context context) {
        return new File(new File(context.getDir("chrome", Context.MODE_PRIVATE), "Default"), "Web Data");
    }

    private static WebDataOps sqliteWebDataOps(SQLiteDatabase db) {
        return new WebDataOps() {
            @Override public boolean hasTable(String name) {
                try (Cursor c = db.rawQuery(
                        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
                        new String[]{name})) {
                    return c.moveToFirst();
                }
            }

            @Override public Set<String> tableColumns(String table) {
                Set<String> columns = new LinkedHashSet<>();
                if (!"keywords".equals(table)) return columns;
                try (Cursor c = db.rawQuery("PRAGMA table_info(keywords)", null)) {
                    while (c.moveToNext()) {
                        String name = c.getString(1);
                        if (name != null && !name.isEmpty()) columns.add(name);
                    }
                }
                return columns;
            }

            @Override public int deleteKeywords(String whereClause) {
                return db.delete("keywords", whereClause, null);
            }

            @Override public void setMeta(String key, String value) {
                ContentValues values = new ContentValues();
                values.put("key", key);
                values.put("value", value);
                db.insertWithOnConflict("meta", null, values, SQLiteDatabase.CONFLICT_REPLACE);
            }

            @Override public void deleteMeta(String key) {
                db.delete("meta", "key = ?", new String[]{key});
            }

            @Override public void runInTransaction(Runnable work) {
                db.beginTransaction();
                try {
                    work.run();
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            }
        };
    }

    /** Must run strictly before native Chrome opens Default/Web Data (Application.attach beforeCall). */
    public static boolean applyPendingWebDataReset(Context context, ScriptStore store) {
        try {
            if (context == null || store == null || !ChromixPolicy.PACKAGE.equals(context.getPackageName())) {
                return false;
            }
            if (!store.consumePendingSearchEngineReset()) return false;
            finalizeResetOnLoad.set(true);
            File dbFile = webDataFile(context);
            if (!dbFile.isFile()) {
                HookInstaller.log("SEARCH_ENGINE_WEBDATA_RESET status=missing_file");
                return true;
            }
            int deleted;
            SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getPath(), null,
                    SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            try {
                deleted = resetWebData(sqliteWebDataOps(db));
            } finally {
                db.close();
            }
            HookInstaller.log("SEARCH_ENGINE_WEBDATA_RESET status="
                    + (deleted >= 0 ? "ok" : "skipped") + " deleted=" + Math.max(0, deleted));
            return deleted >= 0;
        } catch (Throwable failure) {
            HookInstaller.log("SEARCH_ENGINE_WEBDATA_RESET_FAILED type=" + failure.getClass().getName());
            return false;
        }
    }

    public static void finalizePendingResetIfNeeded() {
        if (!finalizeResetOnLoad.get()) return;
        Looper mainLooper = Looper.getMainLooper();
        if (mainLooper != null && Looper.myLooper() != mainLooper) {
            new Handler(mainLooper).post(SearchEnginePolicy::finalizePendingResetIfNeeded);
            return;
        }
        if (!ChromeHostResolver.ready()) return;
        Object profile = regularProfile();
        Object service = templateUrlService(profile);
        if (profile == null || service == null) return;
        if (!finalizeResetOnLoad.compareAndSet(true, false)) return;
        runWhenLoaded(service, () -> {
            if (isDefaultSearchManaged(service)) return;
            List<Engine> beforeVisible = loadEngines(service);
            clearDefaultSearchEnginePrefs(profile);
            Object defaultUrl = defaultTemplateUrl(service);
            String keepKeyword = defaultUrl == null ? "" : keyword(defaultUrl).trim();
            List<String> toRemove = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            collectCustomKeywords(beforeVisible, keepKeyword, seen, toRemove);
            collectCustomKeywords(loadEngines(service), keepKeyword, seen, toRemove);
            for (String kw : toRemove) {
                removeCustomEngine(service, kw);
            }
        });
    }

    public static boolean canBackupRestore() {
        return active
                && ChromeHostResolver.has("turl_service_native_ptr")
                && ChromeHostResolver.has("turl_native_ptr")
                && ChromeHostResolver.has("turl_jni_display_url")
                && ChromeHostResolver.has("turl_jni_add")
                && regularTemplateUrlService() != null;
    }

    public static String displayUrl(Object service, Object templateUrl) {
        if (service == null || templateUrl == null
                || !ChromeHostResolver.has("turl_service_native_ptr")
                || !ChromeHostResolver.has("turl_native_ptr")
                || !ChromeHostResolver.has("turl_jni_display_url")) return "";
        try {
            long servicePtr = ChromeHostResolver.requireField("turl_service_native_ptr").getLong(service);
            long turlPtr = (Long) ChromeHostResolver.call("turl_native_ptr", templateUrl);
            if (servicePtr == 0 || turlPtr == 0) return "";
            var jni = ChromeHostResolver.requireJni("turl_jni_display_url");
            Object result = jni.method().invoke(null, jni.switchNum(), servicePtr, turlPtr);
            return result instanceof String s ? s : "";
        } catch (Throwable failure) {
            return "";
        }
    }

    public static Set<String> existingKeywords(Object service) {
        if (service == null || !isLoaded(service)) return Set.of();
        Set<String> keywords = new LinkedHashSet<>();
        for (Engine engine : loadEngines(service)) {
            if (engine.keyword() != null && !engine.keyword().isEmpty()) keywords.add(engine.keyword());
        }
        for (Object item : loadAllFallback(service)) {
            String kw = keyword(item);
            if (kw != null && !kw.isEmpty()) keywords.add(kw);
        }
        return keywords;
    }

    public static List<CustomEngine> exportCustomEngines(Object service) {
        if (service == null || !isLoaded(service)) return List.of();
        List<CustomEngine> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Engine engine : loadEngines(service)) {
            if (!engine.custom() || engine.prepopulated()) continue;
            String kw = engine.keyword();
            if (kw == null || kw.isEmpty() || kw.startsWith("@") || seen.contains(kw)) continue;
            String rawUrl = displayUrl(service, engine.templateUrl());
            if (rawUrl.isEmpty()) continue;
            try {
                SearchEngineBackup.Entry entry = SearchEngineBackup.validateAndNormalize(
                        engine.displayName(), kw, rawUrl);
                if (seen.add(entry.keyword())) {
                    out.add(new CustomEngine(entry.name(), entry.keyword(), entry.url()));
                }
            } catch (IllegalArgumentException ignored) {
                // Skip entries with unsupported URL templates without logging URL contents.
            }
        }
        return out;
    }

    public static boolean addCustomEngine(Object service, String name, String keyword, String url) {
        if (service == null || !isLoaded(service)
                || !ChromeHostResolver.has("turl_service_native_ptr")
                || !ChromeHostResolver.has("turl_jni_add")) return false;
        try {
            SearchEngineBackup.Entry valid = SearchEngineBackup.validateAndNormalize(name, keyword, url);
            long servicePtr = ChromeHostResolver.requireField("turl_service_native_ptr").getLong(service);
            if (servicePtr == 0) return false;
            var jni = ChromeHostResolver.requireJni("turl_jni_add");
            Object result = jni.method().invoke(null, jni.switchNum(), servicePtr,
                    valid.name(), valid.keyword(), valid.url());
            return Boolean.TRUE.equals(result);
        } catch (Throwable failure) {
            return false;
        }
    }

    public static void fetchIcon(Object profile, Object templateUrl, Handler main, Consumer<Bitmap> callback) {
        if (profile == null || templateUrl == null || main == null || callback == null
                || !ChromeHostResolver.has("omnibox_dse_service_get")
                || !ChromeHostResolver.has("omnibox_dse_icon")) return;
        try {
            Object dseService = ChromeHostResolver.call("omnibox_dse_service_get", null, profile);
            if (dseService == null) return;
            Method getIcon = ChromeHostResolver.require("omnibox_dse_icon");
            Class<?> cbType = getIcon.getParameterTypes()[1];
            Object cbProxy = Proxy.newProxyInstance(cbType.getClassLoader(), new Class<?>[]{cbType},
                    (p, m, args) -> {
                        if (m.getDeclaringClass() == Object.class) {
                            return switch (m.getName()) {
                                case "hashCode" -> System.identityHashCode(p);
                                case "equals" -> p == args[0];
                                case "toString" -> "ChromixDseIconCallback";
                                default -> null;
                            };
                        }
                        if (args != null && args.length == 1 && args[0] != null) {
                            Bitmap bmp = extractStatusIconBitmap(args[0]);
                            if (bmp != null && !bmp.isRecycled()) {
                                main.post(() -> callback.accept(bmp));
                            }
                        }
                        return null;
                    });
            getIcon.invoke(dseService, templateUrl, cbProxy);
        } catch (Throwable ignored) {}
    }

    public static Bitmap extractStatusIconBitmap(Object iconResource) {
        if (iconResource == null) return null;
        if (iconResource instanceof Bitmap bmp) return bmp.isRecycled() ? null : bmp;
        if (!ChromeHostResolver.has("status_icon_bitmap_field")) return null;
        try {
            Object raw = ChromeHostResolver.requireField("status_icon_bitmap_field").get(iconResource);
            return raw instanceof Bitmap bmp && !bmp.isRecycled() ? bmp : null;
        } catch (IllegalAccessException | RuntimeException ignored) {
            return null;
        }
    }

    public static RestoreSummary restoreCustomEngines(Object service, List<CustomEngine> entries) {
        if (service == null || !isLoaded(service)
                || !ChromeHostResolver.has("turl_service_native_ptr")
                || !ChromeHostResolver.has("turl_jni_add")) {
            return new RestoreSummary(0, 0, 0, true);
        }
        if (entries == null || entries.isEmpty()) return new RestoreSummary(0, 0, 0, false);
        Set<String> existing = new LinkedHashSet<>(existingKeywords(service));
        int skipped = 0;
        int failed = 0;
        List<String> attempted = new ArrayList<>();
        for (CustomEngine entry : entries) {
            if (entry == null || entry.keyword() == null) {
                failed++;
                continue;
            }
            String kw = entry.keyword().trim();
            if (existing.contains(kw)) {
                skipped++;
                continue;
            }
            if (addCustomEngine(service, entry.name(), kw, entry.url())) {
                existing.add(kw);
                attempted.add(kw);
            } else {
                failed++;
            }
        }
        int added = 0;
        if (!attempted.isEmpty()) {
            Set<String> after = existingKeywords(service);
            for (String kw : attempted) {
                if (after.contains(kw)) added++;
                else failed++;
            }
        }
        return new RestoreSummary(added, skipped, failed, false);
    }

    public static void exportCustomEnginesWhenLoaded(Consumer<List<CustomEngine>> onDone) {
        if (onDone == null) return;
        if (!canBackupRestore()) {
            onDone.accept(null);
            return;
        }
        Object service = regularTemplateUrlService();
        if (service == null) {
            onDone.accept(null);
            return;
        }
        runWhenLoaded(service, () -> onDone.accept(exportCustomEngines(service)));
    }

    public static void restoreCustomEnginesWhenLoaded(List<CustomEngine> entries, Consumer<RestoreSummary> onDone) {
        if (onDone == null) return;
        if (!canBackupRestore()) {
            onDone.accept(new RestoreSummary(0, 0, 0, true));
            return;
        }
        Object service = regularTemplateUrlService();
        if (service == null) {
            onDone.accept(new RestoreSummary(0, 0, 0, true));
            return;
        }
        runWhenLoaded(service, () -> onDone.accept(restoreCustomEngines(service, entries)));
    }

    public static boolean isLoaded(Object service) {
        if (service == null || !ChromeHostResolver.has("turl_service_is_loaded")) return false;
        try {
            return Boolean.TRUE.equals(ChromeHostResolver.call("turl_service_is_loaded", service));
        } catch (RuntimeException failure) {
            return false;
        }
    }

    public static void runWhenLoaded(Object service, Runnable task) {
        if (service == null || task == null) return;
        if (isLoaded(service)) {
            task.run();
            return;
        }
        if (ChromeHostResolver.has("turl_service_run_loaded")) {
            ChromeHostResolver.call("turl_service_run_loaded", service, task);
        }
    }

    public static Object defaultTemplateUrl(Object service) {
        if (service == null || !isLoaded(service) || !ChromeHostResolver.has("turl_service_default")) return null;
        try {
            return ChromeHostResolver.call("turl_service_default", service);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    public static String keyword(Object templateUrl) {
        return stringGetter("turl_keyword", templateUrl);
    }

    public static String shortName(Object templateUrl) {
        return stringGetter("turl_short_name", templateUrl);
    }

    public static boolean isPrepopulated(Object templateUrl) {
        if (templateUrl == null || !ChromeHostResolver.has("turl_prepopulated")) return false;
        try {
            return Boolean.TRUE.equals(ChromeHostResolver.call("turl_prepopulated", templateUrl));
        } catch (RuntimeException failure) {
            return false;
        }
    }

    public static Bitmap builtInIcon(Object templateUrl) {
        if (templateUrl == null || !ChromeHostResolver.has("turl_builtin_icon")) return null;
        try {
            return (Bitmap) ChromeHostResolver.call("turl_builtin_icon", templateUrl);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    public static boolean isOffTheRecord(Object profile) {
        if (profile == null || !ChromeHostResolver.has("profile_is_otr")) return false;
        try {
            return Boolean.TRUE.equals(ChromeHostResolver.call("profile_is_otr", profile));
        } catch (RuntimeException failure) {
            return false;
        }
    }

    public static boolean isDefaultSearchManaged(Object service) {
        if (service == null || !ChromeHostResolver.has("turl_service_native_ptr")
                || !ChromeHostResolver.has("turl_jni_is_managed")) return false;
        try {
            long nativePtr = ChromeHostResolver.requireField("turl_service_native_ptr").getLong(service);
            if (nativePtr == 0) return false;
            var jni = ChromeHostResolver.requireJni("turl_jni_is_managed");
            return Boolean.TRUE.equals(jni.method().invoke(null, jni.switchNum(), nativePtr));
        } catch (Throwable failure) {
            return false;
        }
    }

    public static boolean setDefaultSearchEngine(Object service, String keyword) {
        if (service == null || keyword == null || keyword.isEmpty() || isDefaultSearchManaged(service)) return false;
        if (!ChromeHostResolver.has("turl_service_native_ptr") || !ChromeHostResolver.has("turl_jni_set_default"))
            return false;
        try {
            long nativePtr = ChromeHostResolver.requireField("turl_service_native_ptr").getLong(service);
            if (nativePtr == 0) return false;
            var jni = ChromeHostResolver.requireJni("turl_jni_set_default");
            jni.method().invoke(null, jni.switchNum(), CHOICE_MADE_LOCATION_OTHER, nativePtr, keyword);
            return true;
        } catch (Throwable failure) {
            return false;
        }
    }

    /** Loads visible engines using Chrome's own CategorizedTemplateUrls (0=search engines, 1=active site search). */
    public static List<Engine> loadEngines(Object service) {
        if (service == null || !isLoaded(service)) return List.of();
        Object defaultUrl = defaultTemplateUrl(service);
        String defaultKeyword = keyword(defaultUrl);
        List<Object> searchEngines = null;
        List<Object> activeCustom = null;
        if (hasCategorizedApi()) {
            Object uniquePtr = null;
            try {
                long nativePtr = ChromeHostResolver.requireField("turl_service_native_ptr").getLong(service);
                if (nativePtr == 0) return List.of();
                var createJni = ChromeHostResolver.requireJni("site_search_cat_create");
                var listJni = ChromeHostResolver.requireJni("site_search_cat_list");
                Method ptrGet = ChromeHostResolver.require("site_search_jni_ptr_get");
                uniquePtr = createJni.method().invoke(null, createJni.switchNum(), nativePtr);
                if (uniquePtr != null) {
                    long catPtr = (Long) ptrGet.invoke(null, uniquePtr);
                    if (catPtr != 0) {
                        searchEngines = castList(listJni.method().invoke(null, listJni.switchNum(), 0, catPtr));
                        activeCustom = castList(listJni.method().invoke(null, listJni.switchNum(), 1, catPtr));
                    }
                }
            } catch (Throwable failure) {
                HookStatus.error("omnibox_engine_bar", failure);
            } finally {
                destroyUniquePtr(uniquePtr);
            }
        }
        if (searchEngines == null) {
            searchEngines = loadAllFallback(service);
            activeCustom = List.of();
        }
        return filterAndSort(defaultUrl, defaultKeyword, searchEngines, activeCustom);
    }

    private static boolean hasCategorizedApi() {
        return ChromeHostResolver.has("turl_service_native_ptr")
                && ChromeHostResolver.has("site_search_cat_create")
                && ChromeHostResolver.has("site_search_cat_list")
                && ChromeHostResolver.has("site_search_jni_ptr_get");
    }

    private static void destroyUniquePtr(Object uniquePtr) {
        if (uniquePtr == null) return;
        try {
            Method destroy = uniquePtr.getClass().getMethod("destroy");
            destroy.invoke(uniquePtr);
        } catch (Throwable ignored) {
            // Best-effort cleanup of native CategorizedTemplateUrls wrapper.
        }
    }

    private static List<Object> loadAllFallback(Object service) {
        if (!ChromeHostResolver.has("turl_service_native_ptr") || !ChromeHostResolver.has("turl_jni_get_all"))
            return List.of();
        try {
            long nativePtr = ChromeHostResolver.requireField("turl_service_native_ptr").getLong(service);
            if (nativePtr == 0) return List.of();
            var jni = ChromeHostResolver.requireJni("turl_jni_get_all");
            ArrayList<Object> list = new ArrayList<>();
            jni.method().invoke(null, jni.switchNum(), nativePtr, list);
            return list;
        } catch (Throwable failure) {
            return List.of();
        }
    }

    static List<Engine> filterAndSort(Object defaultUrl, String defaultKeyword,
            List<?> searchEngines, List<?> activeCustom) {
        List<Engine> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (defaultUrl != null && defaultKeyword != null && !defaultKeyword.isEmpty()) {
            result.add(new Engine(defaultKeyword, shortName(defaultUrl), true,
                    isPrepopulated(defaultUrl), !isPrepopulated(defaultUrl), defaultUrl));
            seen.add(defaultKeyword);
        }
        List<Engine> prepopulated = new ArrayList<>();
        List<Engine> custom = new ArrayList<>();
        if (searchEngines != null) {
            for (Object item : searchEngines) {
                if (item == null) continue;
                String kw = keyword(item);
                if (kw == null || kw.isEmpty() || kw.startsWith("@") || seen.contains(kw)) continue;
                seen.add(kw);
                boolean prep = isPrepopulated(item);
                Engine engine = new Engine(kw, shortName(item), false, prep, !prep, item);
                if (prep) prepopulated.add(engine);
                else custom.add(engine);
            }
        }
        if (activeCustom != null) {
            for (Object item : activeCustom) {
                if (item == null) continue;
                String kw = keyword(item);
                if (kw == null || kw.isEmpty() || kw.startsWith("@") || seen.contains(kw)) continue;
                seen.add(kw);
                custom.add(new Engine(kw, shortName(item), false, false, true, item));
            }
        }
        result.addAll(prepopulated);
        result.addAll(custom);
        return result;
    }

    public static List<Engine> sortForBar(List<Engine> input) {
        List<Engine> out = new ArrayList<>(input.size());
        List<Engine> prepopulated = new ArrayList<>();
        List<Engine> custom = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Engine e : input) {
            if (e == null || e.keyword() == null || e.keyword().isEmpty() || e.keyword().startsWith("@")) continue;
            if (!seen.add(e.keyword())) continue;
            if (e.isDefault()) out.add(0, e);
            else if (e.prepopulated()) prepopulated.add(e);
            else custom.add(e);
        }
        out.addAll(prepopulated);
        out.addAll(custom);
        return out;
    }

    public static Object addObserver(Object service, Runnable onChanged) {
        if (service == null || onChanged == null
                || !ChromeHostResolver.has("turl_service_observer_add")
                || !ChromeHostResolver.has("turl_service_observer_remove")) return null;
        try {
            Method add = ChromeHostResolver.require("turl_service_observer_add");
            Class<?> observerType = add.getParameterTypes()[0];
            Object proxy = Proxy.newProxyInstance(observerType.getClassLoader(), new Class<?>[]{observerType},
                    (p, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return switch (method.getName()) {
                                case "hashCode" -> System.identityHashCode(p);
                                case "equals" -> p == args[0];
                                case "toString" -> "ChromixTemplateUrlObserver";
                                default -> null;
                            };
                        }
                        onChanged.run();
                        return null;
                    });
            add.invoke(service, proxy);
            return proxy;
        } catch (Throwable failure) {
            return null;
        }
    }

    public static void removeObserver(Object service, Object observer) {
        if (service == null || observer == null || !ChromeHostResolver.has("turl_service_observer_remove")) return;
        try {
            ChromeHostResolver.require("turl_service_observer_remove").invoke(service, observer);
        } catch (Throwable ignored) {
            // Best-effort cleanup during detach or destroy.
        }
    }

    public static Object createSiteSearchData(String keyword, String fullName) {
        int[] order = ChromeHostResolver.siteSearchCtorOrder();
        if (order.length != 5 || !ChromeHostResolver.has("omnibox_site_ctor")) return null;
        try {
            Constructor<?> ctor = ChromeHostResolver.requireConstructor("omnibox_site_ctor");
            Object[] args = new Object[5];
            args[order[0]] = keyword;
            args[order[1]] = fullName == null || fullName.isEmpty() ? keyword : fullName;
            args[order[2]] = 0;     // starterPackId
            args[order[3]] = false; // enteredViaSpace
            args[order[4]] = false; // isStarterPackPreview
            return ctor.newInstance(args);
        } catch (Throwable failure) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> castList(Object value) {
        return value instanceof List<?> list ? (List<Object>) list : List.of();
    }

    private static String stringGetter(String key, Object target) {
        if (target == null || !ChromeHostResolver.has(key)) return "";
        try {
            Object value = ChromeHostResolver.call(key, target);
            return value instanceof String s ? s : "";
        } catch (RuntimeException failure) {
            return "";
        }
    }
}
