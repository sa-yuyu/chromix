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
    private final SQLiteOpenHelper database;
    private final java.util.concurrent.atomic.AtomicLong adBlockRevision = new java.util.concurrent.atomic.AtomicLong();
    private volatile AdBlockConfig cachedAdBlockConfig;
    private final java.util.concurrent.ConcurrentHashMap<ChromeFlag, Boolean> flags = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile String cachedExternalDownloader;

    ModuleSettings(SQLiteOpenHelper database) { this.database = database; }

    long adBlockRevision() { return adBlockRevision.get(); }

    void invalidateChrome() {
        flags.clear();
        cachedExternalDownloader = null;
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

    static void writeModuleSettingInTx(SQLiteDatabase db, String section, String payload) {
        ContentValues row = new ContentValues();
        row.put("section", section);
        row.put("payload", payload);
        db.replaceOrThrow("module_settings", null, row);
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

    /** Compare and update under the same SQLite transaction as backup restoration. */
    void updateAdBlockField(String field, Object value, String expected, java.util.function.BooleanSupplier active) throws JSONException {
        SQLiteDatabase db = database.getWritableDatabase(); db.beginTransaction();
        AdBlockConfig next;
        try {
            AdBlockConfig latest = readAdBlockInTx(db);
            if (expected != null && !expected.equals(latest.toJson().toString())) throw new IllegalStateException("广告配置已变化，请重新保存");
            if (!active.getAsBoolean()) throw new java.util.concurrent.CancellationException();
            next = latest.withField(field, value);
            writeAdBlockInTx(db, next);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        publishAdBlock(next);
    }
}
