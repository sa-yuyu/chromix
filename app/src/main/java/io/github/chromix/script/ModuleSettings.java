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

    String startupHomepage() {
        try (Cursor row = database.getReadableDatabase().query("module_settings", new String[]{"payload"},
                "section = ?", new String[]{ScriptStore.STARTUP_HOMEPAGE}, null, null, null)) {
            return row.moveToFirst() ? io.github.chromix.core.StartupHomepage.normalize(row.getString(0)) : "";
        } catch (IllegalArgumentException invalid) { return ""; }
    }

    long adBlockRevision() { return adBlockRevision.get(); }

    void invalidateChrome() {
        cachedWebRtcBlocked = null;
        cachedQuicDisabled = null;
        cachedExternalDownloader = null;
        cachedExternalDownloaderEnabled = null;
    }

    void restoredAdBlock(AdBlockConfig config) {
        cachedAdBlockConfig = config;
        adBlockRevision.incrementAndGet();
    }

    static void createModuleSettings(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE module_settings (section TEXT PRIMARY KEY, payload TEXT NOT NULL)");
    }

    boolean webRtcBlocked() {
        Boolean cached = cachedWebRtcBlocked;
        if (cached != null) return cached;
        try (Cursor c = database.getReadableDatabase().query("module_settings", new String[]{"payload"},
                "section = ?", new String[]{"disableWebRtc"}, null, null, null)) {
            boolean blocked = c.moveToFirst() && "true".equals(c.getString(0));
            cachedWebRtcBlocked = blocked;
            return blocked;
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
        try (Cursor c = database.getReadableDatabase().query("module_settings", new String[]{"payload"},
                "section = ?", new String[]{"disableQuic"}, null, null, null)) {
            boolean disabled = c.moveToFirst() && "true".equals(c.getString(0));
            cachedQuicDisabled = disabled;
            return disabled;
        }
    }

    void setQuicDisabled(boolean disabled) {
        writeModuleSettingInTx(database.getWritableDatabase(), "disableQuic", Boolean.toString(disabled));
        cachedQuicDisabled = disabled;
    }

    String externalDownloader() {
        String cached = cachedExternalDownloader;
        if (cached != null) return cached;
        try (Cursor c = database.getReadableDatabase().query("module_settings", new String[]{"payload"},
                "section = ?", new String[]{"externalDownloader"}, null, null, null)) {
            String value = c.moveToFirst() ? DownloadRequest.packageName(c.getString(0)) : "";
            cachedExternalDownloader = value;
            return value;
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
        try (Cursor c = database.getReadableDatabase().query("module_settings", new String[]{"payload"},
                "section = ?", new String[]{"externalDownloaderEnabled"}, null, null, null)) {
            // Before the independent switch, selecting an application enabled forwarding.
            boolean enabled = c.moveToFirst() ? "true".equals(c.getString(0)) : !externalDownloader().isEmpty();
            cachedExternalDownloaderEnabled = enabled;
            return enabled;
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
        SQLiteDatabase db = database.getReadableDatabase();
        String payload = ScriptStore.readLargeText(db, "module_settings", "payload",
                "section", "adblock", AdBlockConfig.MAX_BYTES);
        if (payload == null) {
            JSONObject initial = AdBlockConfig.defaults().toJson();
            AdBlockPresets.addMissing(initial.getJSONArray("subscriptions"), AdBlockPresets.systemCountry());
            db = database.getWritableDatabase();
            db.execSQL("INSERT OR IGNORE INTO module_settings(section, payload) VALUES('adblock', ?)",
                    new Object[]{initial.toString()});
            payload = ScriptStore.readLargeText(db, "module_settings", "payload", "section", "adblock", AdBlockConfig.MAX_BYTES);
        }
        AdBlockConfig loaded = AdBlockConfig.parse(new JSONObject(payload));
        cachedAdBlockConfig = loaded;
        return loaded;
    }

    static void writeAdBlockInTx(SQLiteDatabase db, AdBlockConfig config) throws JSONException {
        ContentValues row = new ContentValues();
        row.put("section", "adblock"); row.put("payload", config.toJson().toString());
        if (db.insertWithOnConflict("module_settings", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
            throw new IllegalStateException("广告拦截配置保存失败");
        }
    }

    void saveAdBlockConfig(AdBlockConfig config) throws JSONException {
        writeAdBlockInTx(database.getWritableDatabase(), config);
        cachedAdBlockConfig = config;
        adBlockRevision.incrementAndGet();
    }

    /** Compare and update under the same SQLite transaction as backup restoration. */
    void updateAdBlockField(String field, Object value, String expected, java.util.function.BooleanSupplier active) throws JSONException {
        SQLiteDatabase db = database.getWritableDatabase(); db.beginTransaction();
        AdBlockConfig next = null;
        try {
            cachedAdBlockConfig = null;
            JSONObject latest = adBlockConfig().toJson();
            if (expected != null && !expected.equals(latest.toString())) throw new IllegalStateException("广告配置已变化，请重新保存");
            if (!active.getAsBoolean()) throw new java.util.concurrent.CancellationException();
            next = AdBlockConfig.parse(latest.put(field, value));
            writeAdBlockInTx(db, next);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
            if (next != null) {
                cachedAdBlockConfig = next;
                adBlockRevision.incrementAndGet();
            } else {
                cachedAdBlockConfig = null;
            }
        }
    }
}
