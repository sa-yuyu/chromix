package io.github.chromix.script;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import io.github.chromix.adblock.AdBlockConfig;
import io.github.chromix.adblock.AdBlockPresets;
import io.github.chromix.core.DownloadRequest;
import org.json.JSONException;
import org.json.JSONObject;

/** Module settings share the caller's database, transaction and write lock. */
final class ModuleSettings {
    private static final String PENDING_SEARCH_ENGINE_RESET = "pending_search_engine_reset";
    static final String BOTTOM_TOOLBAR_CONFIG = "bottomToolbarConfig";
    static final String BOTTOM_MENU_CATALOG = "bottomMenuCatalog";
    private final SQLiteOpenHelper database;
    private final java.util.concurrent.atomic.AtomicLong adBlockRevision = new java.util.concurrent.atomic.AtomicLong();
    private volatile AdBlockConfig cachedAdBlockConfig;
    private final java.util.concurrent.ConcurrentHashMap<ChromeFlag, Boolean> flags = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile String cachedExternalDownloader;
    private volatile BottomToolbarConfig cachedBottomToolbarConfig;

    ModuleSettings(SQLiteOpenHelper database) { this.database = database; }

    long adBlockRevision() { return adBlockRevision.get(); }

    void invalidateChrome() {
        flags.clear();
        cachedExternalDownloader = null;
        cachedBottomToolbarConfig = null;
    }

    void publishAdBlock(AdBlockConfig config) {
        cachedAdBlockConfig = config;
        adBlockRevision.incrementAndGet();
    }

    static void createModuleSettings(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE module_settings (section TEXT PRIMARY KEY, payload TEXT NOT NULL)");
    }

    // The helper is the owning ScriptStore. Hold its write lock through cache publication.
    private String readSetting(String section) {
        try (Cursor c = database.getReadableDatabase().query("module_settings", new String[]{"payload"},
                "section = ?", new String[]{section}, null, null, null)) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    boolean flag(ChromeFlag flag) {
        Boolean cached = flags.get(flag);
        if (cached != null) return cached;
        synchronized (database) {
            cached = flags.get(flag);
            if (cached != null) return cached;
            String value = readSetting(flag.field);
            boolean enabled = value != null ? "true".equals(value)
                    : flag == ChromeFlag.DOWNLOADER_ENABLED ? !externalDownloader().isEmpty() : flag.defaultValue;
            flags.put(flag, enabled);
            return enabled;
        }
    }

    void setFlag(ChromeFlag flag, boolean enabled) {
        writeModuleSettingInTx(database.getWritableDatabase(), flag.field, Boolean.toString(enabled));
        flags.put(flag, enabled);
    }

    boolean webRtcBlocked() { return flag(ChromeFlag.DISABLE_WEB_RTC); }
    void setWebRtcBlocked(boolean blocked) { setFlag(ChromeFlag.DISABLE_WEB_RTC, blocked); }
    boolean quicDisabled() { return flag(ChromeFlag.DISABLE_QUIC); }
    void setQuicDisabled(boolean disabled) { setFlag(ChromeFlag.DISABLE_QUIC, disabled); }

    boolean pendingSearchEngineReset() {
        synchronized (database) {
            return "true".equals(readSetting(PENDING_SEARCH_ENGINE_RESET));
        }
    }

    void setPendingSearchEngineReset(boolean pending) {
        SQLiteDatabase db = database.getWritableDatabase();
        if (pending) {
            writeModuleSettingInTx(db, PENDING_SEARCH_ENGINE_RESET, "true");
        } else {
            db.delete("module_settings", "section = ?", new String[]{PENDING_SEARCH_ENGINE_RESET});
        }
    }

    boolean consumePendingSearchEngineReset() {
        synchronized (database) {
            if (!"true".equals(readSetting(PENDING_SEARCH_ENGINE_RESET))) return false;
            SQLiteDatabase db = database.getWritableDatabase();
            db.beginTransaction();
            try {
                boolean wasPending = false;
                try (Cursor c = db.query("module_settings", new String[]{"payload"},
                        "section = ?", new String[]{PENDING_SEARCH_ENGINE_RESET}, null, null, null)) {
                    wasPending = c.moveToFirst() && "true".equals(c.getString(0));
                }
                int deleted = db.delete("module_settings", "section = ?", new String[]{PENDING_SEARCH_ENGINE_RESET});
                db.setTransactionSuccessful();
                return wasPending && deleted > 0;
            } finally {
                db.endTransaction();
            }
        }
    }

    static void writeModuleSettingInTx(SQLiteDatabase db, String section, String payload) {
        ContentValues row = new ContentValues();
        row.put("section", section);
        row.put("payload", payload);
        db.replaceOrThrow("module_settings", null, row);
    }

    BottomToolbarConfig bottomToolbarConfig() {
        BottomToolbarConfig cached = cachedBottomToolbarConfig;
        if (cached != null) return cached;
        synchronized (database) {
            cached = cachedBottomToolbarConfig;
            if (cached != null) return cached;
            BottomToolbarConfig loaded = readBottomToolbarInTx(database.getReadableDatabase());
            cachedBottomToolbarConfig = loaded;
            return loaded;
        }
    }

    static BottomToolbarConfig readBottomToolbarInTx(SQLiteDatabase db) {
        try (Cursor c = db.query("module_settings", new String[]{"payload"},
                "section = ?", new String[]{BOTTOM_TOOLBAR_CONFIG}, null, null, null)) {
            return c.moveToFirst() ? BottomToolbarConfig.fromStorage(c.getString(0)) : BottomToolbarConfig.defaults();
        }
    }

    void saveBottomToolbarConfig(BottomToolbarConfig config) throws JSONException {
        BottomToolbarConfig safe = config == null ? BottomToolbarConfig.defaults() : config;
        writeModuleSettingInTx(database.getWritableDatabase(), BOTTOM_TOOLBAR_CONFIG, safe.toJson().toString());
        cachedBottomToolbarConfig = safe;
    }

    java.util.List<BottomToolbarConfig.CatalogEntry> bottomMenuCatalog() {
        synchronized (database) {
            return BottomToolbarConfig.parseCatalog(readSetting(BOTTOM_MENU_CATALOG));
        }
    }

    void updateBottomMenuCatalog(java.util.Map<String, String> entries, boolean incognito) throws JSONException {
        if (incognito || entries == null || entries.isEmpty()) return;
        synchronized (database) {
            String previous = readSetting(BOTTOM_MENU_CATALOG);
            String merged = BottomToolbarConfig.mergeCatalogPayload(previous, entries);
            if (!merged.equals(previous)) {
                writeModuleSettingInTx(database.getWritableDatabase(), BOTTOM_MENU_CATALOG, merged);
            }
        }
    }

    String externalDownloader() {
        String cached = cachedExternalDownloader;
        if (cached != null) return cached;
        synchronized (database) {
            if (cachedExternalDownloader != null) return cachedExternalDownloader;
            String value = readSetting(ChromeBackup.DOWNLOADER);
            cachedExternalDownloader = DownloadRequest.packageName(value == null ? "" : value);
            return cachedExternalDownloader;
        }
    }
    void setExternalDownloader(String target) {
        String normalized = DownloadRequest.packageName(target);
        writeModuleSettingInTx(database.getWritableDatabase(), ChromeBackup.DOWNLOADER, normalized);
        cachedExternalDownloader = normalized;
        flags.remove(ChromeFlag.DOWNLOADER_ENABLED);
    }
    boolean externalDownloaderEnabled() { return flag(ChromeFlag.DOWNLOADER_ENABLED); }
    void setExternalDownloaderEnabled(boolean enabled) { setFlag(ChromeFlag.DOWNLOADER_ENABLED, enabled); }

    void selectDownloader(String target, boolean enabled) {
        String normalized = DownloadRequest.packageName(target);
        SQLiteDatabase db = database.getWritableDatabase();
        db.beginTransaction();
        boolean committed = false;
        try {
            writeModuleSettingInTx(db, ChromeBackup.DOWNLOADER, normalized);
            writeModuleSettingInTx(db, ChromeFlag.DOWNLOADER_ENABLED.field, Boolean.toString(enabled));
            db.setTransactionSuccessful();
            committed = true;
        } finally {
            db.endTransaction();
            if (committed) {
                cachedExternalDownloader = normalized;
                flags.put(ChromeFlag.DOWNLOADER_ENABLED, enabled);
            }
        }
    }

    AdBlockConfig adBlockConfig() throws JSONException {
        AdBlockConfig cached = cachedAdBlockConfig;
        if (cached != null) return cached;
        AdBlockConfig loaded = readAdBlock(database.getReadableDatabase());
        cachedAdBlockConfig = loaded;
        return loaded;
    }

    // A preview or another writer may have outlived the in-memory configuration.
    AdBlockConfig readAdBlockInTx(SQLiteDatabase db) throws JSONException {
        cachedAdBlockConfig = null;
        return readAdBlock(db);
    }

    private AdBlockConfig readAdBlock(SQLiteDatabase db) throws JSONException {
        String payload = ScriptStore.readLargeText(db, "module_settings", "payload",
                "section", "adblock", AdBlockConfig.MAX_BYTES);
        if (payload == null) {
            JSONObject initial = AdBlockConfig.defaults().toJson();
            AdBlockPresets.addMissing(initial.getJSONArray("subscriptions"), AdBlockPresets.systemCountry());
            if (db.isReadOnly()) db = database.getWritableDatabase();
            db.execSQL("INSERT OR IGNORE INTO module_settings(section, payload) VALUES('adblock', ?)",
                    new Object[]{initial.toString()});
            payload = ScriptStore.readLargeText(db, "module_settings", "payload", "section", "adblock", AdBlockConfig.MAX_BYTES);
        }
        return AdBlockConfig.fromStorage(new JSONObject(payload));
    }

    static void writeAdBlockInTx(SQLiteDatabase db, AdBlockConfig config) throws JSONException {
        ContentValues row = new ContentValues();
        row.put("section", "adblock"); row.put("payload", config.toJson().toString());
        if (db.insertWithOnConflict("module_settings", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
            throw new IllegalStateException("广告拦截配置保存失败");
        }
    }

    void saveAdBlockConfig(AdBlockConfig config) throws JSONException {
        AdBlockConfig validated = AdBlockConfig.parse(config.toJson());
        writeAdBlockInTx(database.getWritableDatabase(), validated);
        publishAdBlock(validated);
    }

    interface AdBlockEdit {
        AdBlockConfig apply(AdBlockConfig latest) throws JSONException;
    }

    /** Read and modify the committed configuration inside one write transaction. */
    void editAdBlock(AdBlockEdit edit) throws JSONException {
        SQLiteDatabase db = database.getWritableDatabase(); db.beginTransaction();
        AdBlockConfig next;
        try {
            next = edit.apply(readAdBlockInTx(db));
            writeAdBlockInTx(db, next);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        publishAdBlock(next);
    }
}
