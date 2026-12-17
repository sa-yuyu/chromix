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
    private volatile Boolean cachedWebRtcBlocked;
    private volatile Boolean cachedQuicDisabled;
    private volatile String cachedExternalDownloader;
    private volatile Boolean cachedExternalDownloaderEnabled;

    ModuleSettings(SQLiteOpenHelper database) { this.database = database; }

    long adBlockRevision() { return adBlockRevision.get(); }

    void invalidateChrome() {
        cachedWebRtcBlocked = null;
        cachedQuicDisabled = null;
        cachedExternalDownloader = null;
        cachedExternalDownloaderEnabled = null;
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

    boolean webRtcBlocked() {
        Boolean cached = cachedWebRtcBlocked;
        if (cached != null) return cached;
        synchronized (database) {
            if (cachedWebRtcBlocked != null) return cachedWebRtcBlocked;
            cachedWebRtcBlocked = "true".equals(readSetting("disableWebRtc"));
            return cachedWebRtcBlocked;
        }
    }

    static void writeModuleSettingInTx(SQLiteDatabase db, String section, String payload) {
        ContentValues row = new ContentValues();
        row.put("section", section);
        row.put("payload", payload);
        db.replaceOrThrow("module_settings", null, row);
    }

    void setWebRtcBlocked(boolean blocked) {
        writeModuleSettingInTx(database.getWritableDatabase(), "disableWebRtc", Boolean.toString(blocked));
        cachedWebRtcBlocked = blocked;
    }

    boolean quicDisabled() {
        Boolean cached = cachedQuicDisabled;
        if (cached != null) return cached;
        synchronized (database) {
            if (cachedQuicDisabled != null) return cachedQuicDisabled;
            cachedQuicDisabled = "true".equals(readSetting("disableQuic"));
            return cachedQuicDisabled;
        }
    }

    void setQuicDisabled(boolean disabled) {
        writeModuleSettingInTx(database.getWritableDatabase(), "disableQuic", Boolean.toString(disabled));
        cachedQuicDisabled = disabled;
    }

    String externalDownloader() {
        String cached = cachedExternalDownloader;
        if (cached != null) return cached;
        synchronized (database) {
            if (cachedExternalDownloader != null) return cachedExternalDownloader;
            String value = readSetting("externalDownloader");
            cachedExternalDownloader = DownloadRequest.packageName(value == null ? "" : value);
            return cachedExternalDownloader;
        }
    }
    void setExternalDownloader(String target) {
        String normalized = DownloadRequest.packageName(target);
        writeModuleSettingInTx(database.getWritableDatabase(), "externalDownloader", normalized);
        cachedExternalDownloader = normalized;
    }
    boolean externalDownloaderEnabled() {
        Boolean cached = cachedExternalDownloaderEnabled;
        if (cached != null) return cached;
        synchronized (database) {
            if (cachedExternalDownloaderEnabled != null) return cachedExternalDownloaderEnabled;
            String value = readSetting("externalDownloaderEnabled");
            // Older versions enabled forwarding by selecting an application.
            cachedExternalDownloaderEnabled = value == null ? !externalDownloader().isEmpty() : "true".equals(value);
            return cachedExternalDownloaderEnabled;
        }
    }
    void setExternalDownloaderEnabled(boolean enabled) {
        writeModuleSettingInTx(database.getWritableDatabase(), "externalDownloaderEnabled", Boolean.toString(enabled));
        cachedExternalDownloaderEnabled = enabled;
    }
    void selectDownloader(String target, boolean enabled) {
        String normalized = DownloadRequest.packageName(target);
        SQLiteDatabase db = database.getWritableDatabase();
        db.beginTransaction();
        boolean committed = false;
        try {
            writeModuleSettingInTx(db, "externalDownloader", normalized);
            writeModuleSettingInTx(db, "externalDownloaderEnabled", Boolean.toString(enabled));
            db.setTransactionSuccessful();
            committed = true;
        } finally {
            db.endTransaction();
            if (committed) {
                cachedExternalDownloader = normalized;
                cachedExternalDownloaderEnabled = enabled;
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
