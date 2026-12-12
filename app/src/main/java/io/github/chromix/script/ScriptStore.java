package io.github.chromix.script;

import io.github.chromix.core.RemoteUrls;





import io.github.chromix.BuildConfig;
import io.github.chromix.adblock.AdBlockConfig;
import io.github.chromix.adblock.AdBlockConfigStore;
import io.github.chromix.adblock.AdBlockPresets;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.core.BackupArchive;
import io.github.chromix.core.DownloadRequest;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.EnumSet;
import java.util.EnumMap;
import java.util.Set;
import java.io.InputStream;
import java.io.IOException;
import java.util.UUID;

/** Stored only in Chrome's private data. Backups are explicit and imports are transactional. */
public final class ScriptStore extends SQLiteOpenHelper implements ChromeNetworkPolicy.PolicySource, AdBlockConfigStore {
    public static final int MAX_SCRIPTS = 100;
    public static final int MAX_BACKUP_BYTES = BackupArchive.MAX_BACKUP_BYTES;
    private volatile long valuesRevision;
    private final java.util.concurrent.atomic.AtomicLong scriptRevision = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong adBlockRevision = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.ConcurrentHashMap<String, Integer> policyCache = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile AdBlockConfig cachedAdBlockConfig;
    private volatile Boolean cachedWebRtcBlocked;
    private volatile Boolean cachedQuicDisabled;
    private volatile String cachedExternalDownloader;
    private volatile Boolean cachedExternalDownloaderEnabled;
    private volatile List<Entry> cachedEntries;
    private volatile java.util.Map<String, Entry> cachedById;
    long configurationRevision() { return scriptRevision.get() + valuesRevision; }
    long scriptConfigurationRevision() { return scriptRevision.get(); }
    @Override
    public long adBlockRevision() { return adBlockRevision.get(); }
    private void invalidateEntries() { cachedEntries = null; cachedById = null; }

    List<String> disabledSites(String id) {
        List<String> result = new ArrayList<>(legacyExcludedSites(id));
        try (Cursor c = getReadableDatabase().rawQuery("SELECT key FROM policy WHERE enabled = 0 AND key LIKE 'site:%'", null)) {
            while (c.moveToNext()) result.add(c.getString(0).substring(5));
        }
        return result;
    }
    private final java.util.Map<String, ScriptExclusions> exclusions = new java.util.HashMap<>();
    private final android.util.LruCache<String, UserScript> parsed = new android.util.LruCache<>(32 * 1024 * 1024) {
        @Override protected int sizeOf(String key, UserScript script) { return script.source.length() * 2; }
    };
    private static final class CachedValues {
        final java.util.LinkedHashMap<String, String> entries;
        final long totalBytes;
        CachedValues(java.util.LinkedHashMap<String, String> entries, long totalBytes) {
            this.entries = entries;
            this.totalBytes = totalBytes;
        }
    }
    private final android.util.LruCache<String, CachedValues> valuesCache = new android.util.LruCache<>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String key, CachedValues value) {
            return (int) Math.max(1L, Math.min(Integer.MAX_VALUE, value.totalBytes));
        }
    };

    @Override public synchronized void close() {
        valuesCache.evictAll();
        cachedWebRtcBlocked = null;
        cachedQuicDisabled = null;
        cachedExternalDownloader = null;
        cachedExternalDownloaderEnabled = null;
        super.close();
    }

    public static final class Entry {
        public final String id;
        public final UserScript script;
        public final boolean enabled;
        public final String sourceUrl;
        public final long updatedAt;
        Entry(String id, String source, boolean enabled) {
            this(id, source, enabled, "");
        }
        Entry(String id, String source, boolean enabled, String sourceUrl) {
            this(id, source, enabled, sourceUrl, 0);
        }
        Entry(String id, String source, boolean enabled, String sourceUrl, long updatedAt) {
            this(id, UserScript.parse(source), enabled, sourceUrl, updatedAt);
        }
        Entry(String id, UserScript script, boolean enabled, String sourceUrl, long updatedAt) {
            this.id = id;
            this.script = script;
            this.enabled = enabled;
            this.sourceUrl = sourceUrl.isEmpty() ? "" : ScriptRemote.url(sourceUrl);
            this.updatedAt = updatedAt;
        }
        boolean sameContent(Entry other) {
            return other != null && updatedAt == other.updatedAt && id.equals(other.id) && script.source.equals(other.script.source)
                    && sourceUrl.equals(other.sourceUrl);
        }
    }

    public ScriptStore(Context context) { this(context, "chrome_userscripts.db"); }

    /** A null name creates a private in-memory database for the built-in diagnostic run. */
    public ScriptStore(Context context, String name) {
        super(context.getApplicationContext() == null ? context : context.getApplicationContext(),
                name, null, 9);
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        if (!db.isReadOnly() && db.enableWriteAheadLogging()) {
            db.execSQL("PRAGMA synchronous = NORMAL");
        }
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE scripts (id TEXT PRIMARY KEY, source TEXT NOT NULL, enabled INTEGER NOT NULL, source_url TEXT NOT NULL DEFAULT '', updated_at INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE policy (key TEXT PRIMARY KEY, enabled INTEGER NOT NULL)");
        createModuleSettings(db);
        createValues(db);
        createRules(db);
    }
    @Override public void onUpgrade(SQLiteDatabase db, int before, int after) {
        if (before < 2) createModuleSettings(db);
        if (before < 3) db.execSQL("ALTER TABLE scripts ADD COLUMN source_url TEXT NOT NULL DEFAULT ''");
        if (before < 4) db.execSQL("ALTER TABLE scripts ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0");
        if (before < 5) createValues(db);
        if (before < 6) createRules(db);
        if (before < 8) {
            String payload = readLargeText(db, "module_settings", "payload", "section", "adblock", AdBlockConfig.MAX_BYTES);
            if (payload != null) try {
                JSONObject config = new JSONObject(payload);
                if (Integer.valueOf(1).equals(config.get("version"))) {
                    JSONArray defaults = new JSONArray();
                    AdBlockPresets.addMissing(defaults, AdBlockPresets.systemCountry());
                    config.put("subscriptions", defaults).put("version", 2);
                    writeAdBlockInTx(db, AdBlockConfig.parse(config));
                }
            } catch (JSONException invalid) { throw new IllegalStateException("广告订阅配置无效", invalid); }
        }
        if (before < 9) db.delete("module_settings", "section = ?", new String[]{"mcp"});
    }

    private static void createRules(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE script_rules (script_id TEXT PRIMARY KEY, exclude_match TEXT NOT NULL)");
    }

    public synchronized ScriptExclusions exclusions(String id) {
        ScriptExclusions cached = exclusions.get(id);
        if (cached != null) return cached;
        try (Cursor c = getReadableDatabase().query("script_rules", new String[]{"exclude_match"},
                "script_id = ?", new String[]{id}, null, null, null)) {
            cached = parseExclusions(c.moveToFirst() ? new JSONArray(c.getString(0)) : new JSONArray());
            exclusions.put(id, cached);
            return cached;
        } catch (JSONException invalid) { throw new IllegalStateException("保存的排除规则无效", invalid); }
    }

    private static ScriptExclusions parseExclusions(JSONArray array) throws JSONException {
        if (array.length() > ScriptExclusions.MAX_RULES) throw new IllegalArgumentException("排除规则数量超过限制");
        List<String> rules = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            Object value = array.get(i);
            if (!(value instanceof String)) throw new IllegalArgumentException("排除规则必须是字符串");
            rules.add((String) value);
        }
        return new ScriptExclusions(rules);
    }

    synchronized void saveExclusions(String id, List<String> rules) {
        ScriptExclusions next = new ScriptExclusions(rules);
        if (find(id) == null) throw new IllegalStateException("脚本已删除");
        writeExclusions(getWritableDatabase(), id, next);
        exclusions.put(id, next); scriptRevision.incrementAndGet();
    }

    public synchronized void addExclusion(String id, String rule) {
        replaceExclusion(id, null, rule);
    }

    public synchronized void replaceExclusion(String id, String previous, String rule) {
        List<String> next = new ArrayList<>(exclusions(id).rules);
        String normalized = ScriptExclusions.normalize(rule);
        if (previous != null && !next.remove(previous)) throw new IllegalStateException("规则已变化，请重新打开编辑");
        if (!next.contains(normalized)) next.add(normalized);
        saveExclusions(id, next);
    }

    public synchronized void removeExclusion(String id, String rule) {
        List<String> next = new ArrayList<>(exclusions(id).rules);
        next.remove(rule); saveExclusions(id, next);
    }

    private static void writeExclusions(SQLiteDatabase db, String id, ScriptExclusions rules) {
        ContentValues row = new ContentValues(); row.put("script_id", id);
        row.put("exclude_match", new JSONArray(rules.rules).toString());
        if (db.insertWithOnConflict("script_rules", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
            throw new IllegalStateException("排除规则保存失败");
        }
    }

    public List<String> legacyExcludedSites(String id) {
        List<String> sites = new ArrayList<>();
        String prefix = "script:" + id + ":";
        try (Cursor c = getReadableDatabase().query("policy", new String[]{"key"},
                "key LIKE ? AND enabled = 0", new String[]{prefix + "%"}, null, null, "key")) {
            while (c.moveToNext()) {
                String site = c.getString(0).substring(prefix.length());
                if (!site.isEmpty() && site.equals(RemoteUrls.site("https://" + site + "/"))) sites.add(site);
            }
        }
        return sites;
    }

    public boolean excluded(String id, String url) {
        String site = RemoteUrls.site(url);
        return !allowed("script:" + id + ":" + site) || exclusions(id).matches(url);
    }

    private static void createValues(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE script_values (script_id TEXT PRIMARY KEY, payload TEXT NOT NULL)");
        db.execSQL("CREATE TABLE script_assets (script_id TEXT PRIMARY KEY, source TEXT NOT NULL, payload TEXT NOT NULL)");
    }

    long valuesRevision() { return valuesRevision; }

    private CachedValues cachedValues(String id) throws JSONException {
        CachedValues cached = valuesCache.get(id);
        if (cached != null) return cached;
        String payload = readLargeText(getReadableDatabase(), "script_values", "payload", "script_id", id, Integer.MAX_VALUE);
        java.util.LinkedHashMap<String, String> entries = new java.util.LinkedHashMap<>();
        long totalBytes = 0;
        if (payload != null) {
            JSONObject parsedValues = new JSONObject(payload);
            for (java.util.Iterator<String> keys = parsedValues.keys(); keys.hasNext();) {
                String key = keys.next();
                String value = parsedValues.getString(key);
                entries.put(key, value);
                totalBytes += ScriptValues.entryBytes(key, value);
            }
        }
        CachedValues loaded = new CachedValues(entries, totalBytes);
        valuesCache.put(id, loaded);
        return loaded;
    }

    private static JSONObject toJsonObject(java.util.LinkedHashMap<String, String> entries) throws JSONException {
        JSONObject result = new JSONObject();
        for (java.util.Map.Entry<String, String> entry : entries.entrySet()) {
            result.put(entry.getKey(), entry.getValue());
        }
        return result;
    }

    synchronized JSONObject values(String id) throws JSONException {
        return toJsonObject(cachedValues(id).entries);
    }

    /** Entire batches succeed or fail together; source updates preserve this independent table. */
    synchronized JSONObject changeValues(String id, JSONObject set, JSONArray remove) throws Exception {
        SQLiteDatabase db = getWritableDatabase(); db.beginTransaction();
        boolean committed = false;
        java.util.LinkedHashMap<String, String> nextMap = null;
        long nextBytes = 0;
        try {
            if (find(id) == null) throw new IllegalStateException("脚本已删除");
            CachedValues base = cachedValues(id);
            nextMap = new java.util.LinkedHashMap<>(base.entries);
            nextBytes = base.totalBytes;
            if (set != null) for (java.util.Iterator<String> keys = set.keys(); keys.hasNext();) {
                String key = keys.next();
                String normalized = ScriptValues.validateEntry(key, set.get(key));
                String previous = nextMap.put(key, normalized);
                if (previous != null) nextBytes -= ScriptValues.entryBytes(key, previous);
                nextBytes += ScriptValues.entryBytes(key, normalized);
            }
            if (remove != null) for (int i = 0; i < remove.length(); i++) {
                if (!(remove.get(i) instanceof String)) throw new IllegalArgumentException("无效的存储键");
                String key = remove.getString(i);
                String previous = nextMap.remove(key);
                if (previous != null) nextBytes -= ScriptValues.entryBytes(key, previous);
            }
            if (nextMap.size() > ScriptValues.MAX_KEYS) {
                throw new IllegalArgumentException("脚本存储键数量超过 1024 上限");
            }
            if (nextBytes > ScriptValues.MAX_TOTAL_BYTES) {
                throw new IllegalArgumentException("脚本存储总大小超过 8 MiB 上限");
            }
            JSONObject next = toJsonObject(nextMap);
            if (base.entries.equals(nextMap)) return next;
            writeValues(db, id, next);
            db.setTransactionSuccessful();
            committed = true;
            return next;
        } finally {
            db.endTransaction();
            if (committed) {
                valuesCache.put(id, new CachedValues(nextMap, nextBytes));
                valuesRevision++;
            }
        }
    }

    private static void writeValues(SQLiteDatabase db, String id, JSONObject values) {
        ContentValues row = new ContentValues();
        row.put("script_id", id); row.put("payload", values.toString());
        if (db.insertWithOnConflict("script_values", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
            throw new IllegalStateException("脚本数据保存失败");
        }
    }

    synchronized String assetPayload(Entry entry) {
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery("SELECT 1 FROM script_assets WHERE script_id = ? AND source = ?",
                new String[]{entry.id, entry.script.source})) {
            if (!c.moveToFirst()) return null;
        }
        return readLargeText(db, "script_assets", "payload", "script_id", entry.id, ScriptDependencies.MAX_CACHE_BYTES);
    }

    JSONObject assets(Entry entry) throws JSONException {
        return decodeAssets(assetPayload(entry));
    }

    static JSONObject decodeAssets(String payload) throws JSONException {
        if (payload == null) return null;
        JSONObject assets = new JSONObject(payload);
        return assets.optInt("format") == ScriptDependencies.CACHE_FORMAT ? assets : null;
    }

    synchronized void cacheAssets(Entry entry, JSONObject assets) {
        if (!entry.sameContent(find(entry.id))) return;
        ContentValues row = new ContentValues(); row.put("script_id", entry.id);
        row.put("source", entry.script.source); row.put("payload", assets.toString());
        getWritableDatabase().insertWithOnConflict("script_assets", null, row, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static void createModuleSettings(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE module_settings (section TEXT PRIMARY KEY, payload TEXT NOT NULL)");
    }

    @Override public boolean webRtcBlocked() {
        Boolean cached = cachedWebRtcBlocked;
        if (cached != null) return cached;
        try (Cursor c = getReadableDatabase().query("module_settings", new String[]{"payload"},
                "section = ?", new String[]{"disableWebRtc"}, null, null, null)) {
            boolean blocked = c.moveToFirst() && "true".equals(c.getString(0));
            cachedWebRtcBlocked = blocked;
            return blocked;
        }
    }

    private static void writeModuleSettingInTx(SQLiteDatabase db, String section, String payload) {
        ContentValues row = new ContentValues();
        row.put("section", section);
        row.put("payload", payload);
        db.replaceOrThrow("module_settings", null, row);
    }

    public synchronized void setWebRtcBlocked(boolean blocked) {
        writeModuleSettingInTx(getWritableDatabase(), "disableWebRtc", Boolean.toString(blocked));
        cachedWebRtcBlocked = blocked;
    }

    @Override public boolean quicDisabled() {
        Boolean cached = cachedQuicDisabled;
        if (cached != null) return cached;
        try (Cursor c = getReadableDatabase().query("module_settings", new String[]{"payload"},
                "section = ?", new String[]{"disableQuic"}, null, null, null)) {
            boolean disabled = c.moveToFirst() && "true".equals(c.getString(0));
            cachedQuicDisabled = disabled;
            return disabled;
        }
    }

    public synchronized void setQuicDisabled(boolean disabled) {
        writeModuleSettingInTx(getWritableDatabase(), "disableQuic", Boolean.toString(disabled));
        cachedQuicDisabled = disabled;
    }

    public String externalDownloader() {
        String cached = cachedExternalDownloader;
        if (cached != null) return cached;
        try (Cursor c = getReadableDatabase().query("module_settings", new String[]{"payload"},
                "section = ?", new String[]{"externalDownloader"}, null, null, null)) {
            String value = c.moveToFirst() ? DownloadRequest.packageName(c.getString(0)) : "";
            cachedExternalDownloader = value;
            return value;
        }
    }
    synchronized void setExternalDownloader(String target) {
        String normalized = DownloadRequest.packageName(target);
        writeModuleSettingInTx(getWritableDatabase(), "externalDownloader", normalized);
        cachedExternalDownloader = normalized;
    }
    public boolean externalDownloaderEnabled() {
        Boolean cached = cachedExternalDownloaderEnabled;
        if (cached != null) return cached;
        try (Cursor c = getReadableDatabase().query("module_settings", new String[]{"payload"},
                "section = ?", new String[]{"externalDownloaderEnabled"}, null, null, null)) {
            // Before the independent switch, selecting an application enabled forwarding.
            boolean enabled = c.moveToFirst() ? "true".equals(c.getString(0)) : !externalDownloader().isEmpty();
            cachedExternalDownloaderEnabled = enabled;
            return enabled;
        }
    }
    synchronized void setExternalDownloaderEnabled(boolean enabled) {
        writeModuleSettingInTx(getWritableDatabase(), "externalDownloaderEnabled", Boolean.toString(enabled));
        cachedExternalDownloaderEnabled = enabled;
    }
    public synchronized void selectDownloader(String target, boolean enabled) {
        String normalized = DownloadRequest.packageName(target);
        SQLiteDatabase db = getWritableDatabase();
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

    private JSONObject chromeBackup() throws JSONException {
        return new JSONObject()
                .put("disableWebRtc", webRtcBlocked())
                .put("disableQuic", quicDisabled())
                .put("externalDownloader", externalDownloader())
                .put("externalDownloaderEnabled", externalDownloaderEnabled())
                .put("confirmDownload", optedIn(CONFIRM_DOWNLOAD))
                .put("pageInfoEntry", allowed(PAGE_INFO_ENTRY))
                .put("hideSearchHistory", optedIn(HIDE_SEARCH_HISTORY))
                .put("appMenuEntry", allowed(APP_MENU_ENTRY));
    }

    public enum RestoreMode { REPLACE, MERGE }

    public record DataOverview(int scriptCount, long scriptBytes, int subscriptionCount,
                               int customRuleCount, int disabledSiteCount) { }

    public synchronized DataOverview dataOverview() {
        List<Entry> entries = all();
        long bytes = 0;
        for (Entry entry : entries) bytes += ScriptDetails.bytes(entry.script);
        int subs = 0, rules = 0, sites = 0;
        try {
            AdBlockConfig ad = adBlockConfig();
            JSONObject obj = ad.toJson();
            subs = ad.customSubscriptionCount;
            rules = AdBlockConfig.countRuleLines(obj.optString("customRules"));
            JSONArray disabled = obj.optJSONArray("disabledSites");
            sites = disabled == null ? 0 : disabled.length();
        } catch (Exception ignored) { }
        return new DataOverview(entries.size(), bytes, subs, rules, sites);
    }

    @Override
    public synchronized AdBlockConfig adBlockConfig() throws JSONException {
        AdBlockConfig cached = cachedAdBlockConfig;
        if (cached != null) return cached;
        SQLiteDatabase db = getReadableDatabase();
        String payload = readLargeText(db, "module_settings", "payload",
                "section", "adblock", AdBlockConfig.MAX_BYTES);
        if (payload == null) {
            JSONObject initial = AdBlockConfig.defaults().toJson();
            AdBlockPresets.addMissing(initial.getJSONArray("subscriptions"), AdBlockPresets.systemCountry());
            db = getWritableDatabase();
            db.execSQL("INSERT OR IGNORE INTO module_settings(section, payload) VALUES('adblock', ?)",
                    new Object[]{initial.toString()});
            payload = readLargeText(db, "module_settings", "payload", "section", "adblock", AdBlockConfig.MAX_BYTES);
        }
        AdBlockConfig loaded = AdBlockConfig.parse(new JSONObject(payload));
        cachedAdBlockConfig = loaded;
        return loaded;
    }

    private static void writeAdBlockInTx(SQLiteDatabase db, AdBlockConfig config) throws JSONException {
        ContentValues row = new ContentValues();
        row.put("section", "adblock"); row.put("payload", config.toJson().toString());
        if (db.insertWithOnConflict("module_settings", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
            throw new IllegalStateException("广告拦截配置保存失败");
        }
    }

    public synchronized void saveAdBlockConfig(AdBlockConfig config) throws JSONException {
        writeAdBlockInTx(getWritableDatabase(), config);
        cachedAdBlockConfig = config;
        adBlockRevision.incrementAndGet();
    }

    /** Compare and update under the same SQLite transaction as backup restoration. */
    @Override
    public synchronized void updateAdBlockField(String field, Object value, String expected, java.util.function.BooleanSupplier active) throws JSONException {
        SQLiteDatabase db = getWritableDatabase(); db.beginTransaction();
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

    public synchronized List<Entry> all() {
        List<Entry> cached = cachedEntries;
        if (cached != null) return new ArrayList<>(cached);
        List<Entry> result = new ArrayList<>();
        java.util.Map<String, Entry> byId = new java.util.HashMap<>();
        try (Cursor c = getReadableDatabase().query("scripts", new String[]{"id", "enabled", "source_url", "updated_at"},
                null, null, null, null, "rowid")) {
            while (c.moveToNext()) {
                Entry item = entry(c);
                result.add(item);
                byId.put(item.id, item);
            }
        }
        cachedById = java.util.Collections.unmodifiableMap(byId);
        cachedEntries = java.util.Collections.unmodifiableList(new ArrayList<>(result));
        return result;
    }

    public Entry find(String id) {
        if (id == null) return null;
        java.util.Map<String, Entry> byId = cachedById;
        if (byId != null) return byId.get(id);
        synchronized (this) {
            byId = cachedById;
            if (byId != null) return byId.get(id);
            all();
            return cachedById.get(id);
        }
    }

    private Entry entry(Cursor c) {
        String id = c.getString(0);
        UserScript script = parsed.get(id);
        if (script == null) {
            script = UserScript.parse(readLargeText(getReadableDatabase(), "scripts", "source", "id", id, UserScript.MAX_BYTES));
            parsed.put(id, script);
        }
        return new Entry(id, script, c.getInt(1) != 0, c.getString(2), c.getLong(3));
    }

    /** Keep each CursorWindow row small, including NULs and UTF-8 split across chunks.
     * Identifiers below are internal constants, never user input. Call under the store lock. */
    private static String readLargeText(SQLiteDatabase db, String table, String column, String key, String id, int limit) {
        String field = "CAST(" + column + " AS BLOB)", from = " FROM " + table + " WHERE " + key + " = ?";
        int size;
        try (Cursor c = db.rawQuery("SELECT length(" + field + ")" + from, new String[]{id})) {
            if (!c.moveToFirst()) return null;
            long length = c.getLong(0);
            if (length < 0 || length > limit) throw new IllegalStateException("保存的脚本内容超过大小限制");
            size = (int) length;
        }
        byte[] bytes = new byte[size];
        for (int offset = 0; offset < size;) {
            try (Cursor c = db.rawQuery("SELECT substr(" + field + ", ?, 262144)" + from,
                    new String[]{String.valueOf(offset + 1), id})) {
                if (!c.moveToFirst()) throw new IllegalStateException("脚本已删除");
                byte[] chunk = c.getBlob(0);
                if (chunk.length == 0 || chunk.length > size - offset) throw new IllegalStateException("脚本内容不完整");
                System.arraycopy(chunk, 0, bytes, offset, chunk.length); offset += chunk.length;
            }
        }
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    public Entry duplicate(UserScript script, String exceptId) {
        for (Entry e : all()) {
            if (!e.id.equals(exceptId) && e.script.name.equals(script.name)
                    && e.script.namespace.equals(script.namespace)) return e;
        }
        return null;
    }

    public synchronized String save(String id, String source, boolean enabled) {
        Entry previous = id == null ? null : find(id);
        return save(id, source, enabled, previous == null ? "" : previous.sourceUrl);
    }

    private record SavedScript(String id, UserScript script) {}

    private SavedScript writeScriptInTx(SQLiteDatabase db, String id, String source, boolean enabled, String sourceUrl,
            boolean reinstall) {
        UserScript parsedScript = UserScript.parse(source);
        Entry previous = id == null ? null : find(id);
        if (duplicate(parsedScript, id) != null) throw new IllegalArgumentException("已存在同名、同命名空间脚本，请编辑原脚本");
        if (id == null) {
            if (all().size() >= MAX_SCRIPTS) throw new IllegalArgumentException("最多保存 100 个脚本");
            id = UUID.randomUUID().toString();
        } else if (previous == null) throw new IllegalArgumentException("脚本已被删除");
        ContentValues row = new ContentValues();
        row.put("id", id); row.put("source", parsedScript.source); row.put("enabled", enabled ? 1 : 0);
        row.put("source_url", sourceUrl.isEmpty() ? "" : ScriptRemote.url(sourceUrl));
        boolean refreshAssets = reinstall && previous != null
                && (!parsedScript.values("require").isEmpty() || !parsedScript.values("resource").isEmpty());
        long updatedAt = System.currentTimeMillis();
        if (previous != null && previous.script.source.equals(parsedScript.source)) {
            // In-flight loads and precompiled scripts must not survive a same-source dependency refresh.
            if (!refreshAssets) updatedAt = previous.updatedAt;
            else if (updatedAt == previous.updatedAt) updatedAt++;
        }
        row.put("updated_at", updatedAt);
        if (reinstall && previous != null) db.delete("script_assets", "script_id = ?", new String[]{id});
        persistScript(db, row, previous);
        return new SavedScript(id, parsedScript);
    }

    private static void persistScript(SQLiteDatabase db, ContentValues row, Entry previous) {
        // all() uses rowid for the default order. REPLACE deletes the row and appends a new one.
        if (previous == null) {
            db.insertOrThrow("scripts", null, row);
        } else if (db.update("scripts", row, "id = ?", new String[]{previous.id}) != 1) {
            throw new IllegalStateException("脚本保存失败");
        }
    }

    private String save(String id, String source, boolean enabled, String sourceUrl) {
        SavedScript saved = writeScriptInTx(getWritableDatabase(), id, source, enabled, sourceUrl, false);
        this.parsed.put(saved.id, saved.script); invalidateEntries(); scriptRevision.incrementAndGet();
        return saved.id;
    }

    /** Reject stale previews; preserve the latest enable flag and per-site policy on updates. */
    public synchronized String installOnline(Entry expected, String source, String origin) {
        return installOnline(expected, source, origin, null);
    }

    synchronized String installOnline(Entry expected, String source, String origin, String assets) {
        SQLiteDatabase db = getWritableDatabase(); db.beginTransaction();
        SavedScript saved = null;
        try {
            Entry current = expected == null ? null : find(expected.id);
            if (expected != null && !expected.sameContent(current)) {
                throw new IllegalStateException("脚本已修改或删除，请重新检查更新");
            }
            UserScript parsedScript = UserScript.parse(source);
            if (expected != null && (!expected.script.name.equals(parsedScript.name)
                    || !expected.script.namespace.equals(parsedScript.namespace))) {
                throw new IllegalArgumentException("脚本身份与预览不一致");
            }
            saved = writeScriptInTx(db, current == null ? null : current.id, source,
                    current == null || current.enabled, origin, true);
            if (assets != null) {
                ContentValues row = new ContentValues();
                row.put("script_id", saved.id); row.put("source", saved.script.source); row.put("payload", assets);
                db.insertOrThrow("script_assets", null, row);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        parsed.put(saved.id, saved.script);
        invalidateEntries();
        scriptRevision.incrementAndGet();
        return saved.id;
    }

    public synchronized void enable(String id, boolean enabled) {
        ContentValues row = new ContentValues(); row.put("enabled", enabled ? 1 : 0);
        getWritableDatabase().update("scripts", row, "id = ?", new String[]{id});
        invalidateEntries();
        scriptRevision.incrementAndGet();
    }

    public synchronized void delete(String id) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        boolean committed = false;
        try {
            db.delete("scripts", "id = ?", new String[]{id});
            db.delete("script_values", "script_id = ?", new String[]{id});
            db.delete("script_assets", "script_id = ?", new String[]{id});
            db.delete("script_rules", "script_id = ?", new String[]{id});
            db.delete("policy", "key LIKE ?", new String[]{"script:" + id + ":%"});
            db.setTransactionSuccessful();
            committed = true;
        } finally {
            db.endTransaction();
            if (committed) {
                parsed.remove(id); exclusions.remove(id); valuesCache.remove(id); invalidateEntries(); policyCache.clear();
                valuesRevision++; scriptRevision.incrementAndGet();
            }
        }
    }

    public boolean allowed(String key) {
        return policyValue(key, true);
    }

    public static final String COOKIE_HTTP_ONLY = "permission:cookieHttpOnly";
    public static final String PAGE_INFO_ENTRY = "ui:page_info_entry";
    public static final String HIDE_SEARCH_HISTORY = "ui:hide_search_history";
    public static final String CONFIRM_DOWNLOAD = "ui:confirm_download";
    public static final String APP_MENU_ENTRY = "ui:app_menu_entry";

    public static String cookiePermission(String id) { return "script:" + id + ":permission:cookieHttpOnly"; }

    /** Sensitive permissions must never inherit the default-on site policy. */
    public boolean optedIn(String key) { return policyValue(key, false); }

    public boolean cookieHttpOnly(String id) {
        return optedIn(COOKIE_HTTP_ONLY) && optedIn(cookiePermission(id));
    }

    private boolean policyValue(String key, boolean defaultValue) {
        Integer cached = policyCache.get(key);
        if (cached != null) return cached == -1 ? defaultValue : cached != 0;
        try (Cursor c = getReadableDatabase().query("policy", new String[]{"enabled"},
                "key = ?", new String[]{key}, null, null, null)) {
            int val = c.moveToFirst() ? (c.getInt(0) != 0 ? 1 : 0) : -1;
            if (policyCache.size() > 512) policyCache.clear();
            policyCache.put(key, val);
            return val == -1 ? defaultValue : val != 0;
        }
    }

    private static void writePolicyInTx(SQLiteDatabase db, String key, boolean enabled) {
        ContentValues row = new ContentValues(); row.put("key", key); row.put("enabled", enabled ? 1 : 0);
        if (db.insertWithOnConflict("policy", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
            throw new IllegalStateException("设置保存失败");
        }
    }

    public synchronized void policy(String key, boolean enabled) {
        writePolicyInTx(getWritableDatabase(), key, enabled);
        policyCache.put(key, enabled ? 1 : 0);
        if (isScriptPolicyKey(key)) scriptRevision.incrementAndGet();
    }

    public boolean runnable(Entry entry, String url) {
        String site = RemoteUrls.site(url);
        return !site.isEmpty() && entry.enabled && entry.script.limitations.isEmpty()
                && entry.script.matches(url) && allowed("global") && allowed("site:" + site)
                && !excluded(entry.id, url);
    }

    public synchronized String backup() throws JSONException {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            String json = new JSONObject().put("format", "chrome-enhancements").put("version", 2)
                    .put("userscripts", scriptBackup()).put("adblock", adBlockConfig().toBackupJson())
                    .put("chrome", chromeBackup()).toString(2);
            checkBackupSize(json);
            db.setTransactionSuccessful();
            return json;
        } finally { db.endTransaction(); }
    }

    public synchronized byte[] backup(Set<BackupArchive.Part> selected) throws JSONException, IOException {
        java.util.Map<BackupArchive.Part, String> sections = collectBackupSections(selected);
        return BackupArchive.write(sections, buildManifest());
    }

    public synchronized void backupToFile(Set<BackupArchive.Part> selected, java.io.File target) throws JSONException, IOException {
        java.util.Map<BackupArchive.Part, String> sections = collectBackupSections(selected);
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(target)) {
            BackupArchive.write(out, sections, buildManifest());
        }
    }

    private java.util.Map<BackupArchive.Part, String> collectBackupSections(Set<BackupArchive.Part> selected) throws JSONException {
        requireSelection(selected);
        java.util.Map<BackupArchive.Part, String> sections = new EnumMap<>(BackupArchive.Part.class);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (BackupArchive.Part part : selected) {
                JSONObject data = switch (part) {
                    case USERSCRIPTS -> scriptBackup();
                    case ADBLOCK -> adBlockConfig().toBackupJson();
                    case CHROME -> chromeBackup();
                };
                sections.put(part, new JSONObject().put("format", "chrome-enhancements-section")
                        .put("version", 1).put("section", part.key).put("data", data).toString());
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        return sections;
    }

    private static String buildManifest() throws JSONException {
        return new JSONObject()
                .put("format", "chromix-backup-manifest")
                .put("version", 1)
                .put("exportedAt", System.currentTimeMillis())
                .put("moduleVersion", BuildConfig.VERSION_NAME)
                .put("moduleCode", BuildConfig.VERSION_CODE)
                .toString();
    }

    private static boolean isScriptPolicyKey(String key) {
        return key.equals("global") || key.equals(COOKIE_HTTP_ONLY)
                || key.startsWith("site:") || key.startsWith("script:");
    }

    private static void requireSelection(Set<BackupArchive.Part> selected) {
        if (selected.isEmpty()) throw new IllegalArgumentException("请至少勾选一项备份内容");
    }

    private JSONObject scriptBackup() throws JSONException {
        JSONObject root = new JSONObject();
        JSONArray scripts = new JSONArray();
        for (Entry e : all()) scripts.put(new JSONObject().put("id", e.id)
                .put("source", e.script.source).put("enabled", e.enabled).put("sourceUrl", e.sourceUrl)
                .put("updatedAt", e.updatedAt).put("values", values(e.id))
                .put("excludeMatch", new JSONArray(exclusions(e.id).rules)));
        root.put("scripts", scripts);
        JSONObject policies = new JSONObject();
        try (Cursor c = getReadableDatabase().query("policy", null, null, null, null, null, null)) {
            while (c.moveToNext()) {
                String key = c.getString(c.getColumnIndexOrThrow("key"));
                if (!isScriptPolicyKey(key)) continue;
                policies.put(key, c.getInt(c.getColumnIndexOrThrow("enabled")) != 0);
            }
        }
        return root.put("policies", policies);
    }

    private static void checkBackupSize(String json) {
        if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_BACKUP_BYTES) {
            throw new IllegalArgumentException("模块备份超过 64 MiB，请减少脚本或规则数据后重试");
        }
    }

    private static final class Backup {
        final List<Entry> scripts = new ArrayList<>();
        final java.util.Map<String, Boolean> policies = new java.util.LinkedHashMap<>();
        final java.util.Map<String, JSONObject> values = new java.util.LinkedHashMap<>();
        final java.util.Map<String, ScriptExclusions> exclusions = new java.util.LinkedHashMap<>();
        boolean includesScripts;
        int strippedHttpOnlyPermissions;
        int strippedTrustedSubscriptions;
        AdBlockConfig adblock;
        int customRuleCount;
        int disabledSiteCount;
        Boolean disableWebRtc;
        Boolean disableQuic;
        String externalDownloader;
        Boolean externalDownloaderEnabled;
        Boolean confirmDownload;
        Boolean pageInfoEntry;
        Boolean hideSearchHistory;
        Boolean appMenuEntry;
        long exportedAt;
        String moduleVersion = "";
    }

    public static final class BackupPreview {
        private final Backup backup;
        private final EnumSet<BackupArchive.Part> available;
        private final EnumSet<BackupArchive.Part> missing;
        public final int scriptCount;
        public final boolean includesScripts;
        public final boolean includesAdBlock;
        public final int subscriptionCount;
        public final int customRuleCount;
        public final int disabledSiteCount;
        public final boolean includesChrome;
        public final int strippedHttpOnlyPermissions;
        public final int strippedTrustedSubscriptions;
        public final long exportedAt;
        public final String moduleVersion;
        private BackupPreview(Backup backup, Set<BackupArchive.Part> selected) {
            this.backup = backup;
            includesScripts = backup.includesScripts;
            scriptCount = backup.scripts.size(); includesAdBlock = backup.adblock != null;
            subscriptionCount = includesAdBlock ? backup.adblock.customSubscriptionCount : 0;
            customRuleCount = backup.customRuleCount;
            disabledSiteCount = backup.disabledSiteCount;
            includesChrome = backup.disableWebRtc != null;
            strippedHttpOnlyPermissions = backup.strippedHttpOnlyPermissions;
            strippedTrustedSubscriptions = backup.strippedTrustedSubscriptions;
            exportedAt = backup.exportedAt;
            moduleVersion = backup.moduleVersion;
            available = EnumSet.noneOf(BackupArchive.Part.class);
            if (includesScripts) available.add(BackupArchive.Part.USERSCRIPTS);
            if (includesAdBlock) available.add(BackupArchive.Part.ADBLOCK);
            if (includesChrome) available.add(BackupArchive.Part.CHROME);
            missing = EnumSet.copyOf(selected);
            missing.removeAll(available);
            if (available.isEmpty()) {
                throw new IllegalArgumentException("备份中没有勾选的内容，请调整勾选项后重试");
            }
        }
        public EnumSet<BackupArchive.Part> availableParts() { return EnumSet.copyOf(available); }
        public String partDetail(BackupArchive.Part part) {
            return switch (part) {
                case USERSCRIPTS -> scriptCount + " 个脚本，含脚本数据与站点规则";
                case ADBLOCK -> subscriptionCount + " 个自定义订阅"
                        + (customRuleCount > 0 ? " · " + customRuleCount + " 条规则" : "")
                        + (disabledSiteCount > 0 ? " · " + disabledSiteCount + " 个站点例外" : "");
                case CHROME -> "WebRTC、QUIC、下载器与快捷入口";
            };
        }
        public String contents() { return contents(available); }
        public String contents(Set<BackupArchive.Part> chosen) {
            List<String> parts = new ArrayList<>();
            if (includesScripts && chosen.contains(BackupArchive.Part.USERSCRIPTS)) parts.add("用户脚本（" + scriptCount + " 个）");
            if (includesAdBlock && chosen.contains(BackupArchive.Part.ADBLOCK)) parts.add("广告拦截（" + subscriptionCount + " 个自定义订阅）");
            if (includesChrome && chosen.contains(BackupArchive.Part.CHROME)) parts.add("Chrome 设置");
            return String.join("、", parts);
        }
        public String missingContents() {
            List<String> parts = new ArrayList<>();
            for (BackupArchive.Part part : missing) parts.add(part.title);
            return String.join("、", parts);
        }
        public String strippedSecurityNote() { return strippedSecurityNote(available); }
        public String strippedSecurityNote(Set<BackupArchive.Part> chosen) {
            int httpOnly = chosen.contains(BackupArchive.Part.USERSCRIPTS) ? strippedHttpOnlyPermissions : 0;
            int trusted = chosen.contains(BackupArchive.Part.ADBLOCK) ? strippedTrustedSubscriptions : 0;
            if (httpOnly + trusted == 0) return "";
            List<String> items = new ArrayList<>();
            if (httpOnly > 0) items.add(httpOnly + " 项 HttpOnly Cookie 授权");
            if (trusted > 0) items.add(trusted + " 个受信任广告订阅标记");
            return "出于安全考虑，导入时已自动移除 " + String.join("与", items) + "；如需开启请在恢复后手动重新授权。";
        }
    }

    /** Parse selected sections completely before asking to replace data or writing anything. */
    private static Backup parseBackup(String json, Set<BackupArchive.Part> selected) throws JSONException {
        checkBackupSize(json);
        if (!json.trim().startsWith("{")) {
            throw new IllegalArgumentException("请选择 ZIP 或 JSON 数据备份；安装 .user.js 请使用“导入脚本”");
        }
        JSONObject root = new JSONObject(json);
        Backup backup = new Backup();
        if ("chrome-enhancements".equals(root.get("format")) && Integer.valueOf(2).equals(root.get("version"))) {
            // These sections were mandatory in the original whole-module format.
            JSONObject scripts = root.getJSONObject("userscripts"), adblock = root.getJSONObject("adblock");
            if (selected.contains(BackupArchive.Part.ADBLOCK)) parseSection(backup, BackupArchive.Part.ADBLOCK, adblock);
            if (selected.contains(BackupArchive.Part.CHROME) && root.has("chrome")) {
                parseSection(backup, BackupArchive.Part.CHROME, root.getJSONObject("chrome"));
            }
            root = scripts;
        } else if (!("chrome-userscripts".equals(root.get("format")) && Integer.valueOf(1).equals(root.get("version")))) {
            throw new IllegalArgumentException("不支持的备份格式或版本");
        }
        if (selected.contains(BackupArchive.Part.USERSCRIPTS)) parseSection(backup, BackupArchive.Part.USERSCRIPTS, root);
        return backup;
    }

    private static void parseSection(Backup backup, BackupArchive.Part part, JSONObject data) throws JSONException {
        switch (part) {
            case USERSCRIPTS -> { parseScripts(backup, data); backup.includesScripts = true; }
            case ADBLOCK -> {
                backup.adblock = AdBlockConfig.parseForBackup(data);
                backup.strippedTrustedSubscriptions += backup.adblock.strippedTrustedSubscriptions;
                backup.customRuleCount = AdBlockConfig.countRuleLines(data.optString("customRules"));
                JSONArray sites = data.optJSONArray("disabledSites");
                backup.disabledSiteCount = sites == null ? 0 : sites.length();
            }
            case CHROME -> {
                Object blocked = data.get("disableWebRtc");
                if (!(blocked instanceof Boolean)) throw new IllegalArgumentException("备份中的 WebRTC 开关无效");
                backup.disableWebRtc = (Boolean) blocked;
                if (data.has("disableQuic")) {
                    Object quic = data.get("disableQuic");
                    if (!(quic instanceof Boolean)) throw new IllegalArgumentException("备份中的 QUIC 开关无效");
                    backup.disableQuic = (Boolean) quic;
                }
                if (data.has("externalDownloader")) {
                    Object target = data.get("externalDownloader");
                    if (!(target instanceof String)) throw new IllegalArgumentException("下载器设置必须是应用包名");
                    backup.externalDownloader = DownloadRequest.packageName((String) target);
                    backup.externalDownloaderEnabled = !backup.externalDownloader.isEmpty();
                }
                if (data.has("externalDownloaderEnabled")) {
                    Object enabled = data.get("externalDownloaderEnabled");
                    if (!(enabled instanceof Boolean)) throw new IllegalArgumentException("备份中的自定义下载器开关无效");
                    backup.externalDownloaderEnabled = (Boolean) enabled;
                }
                if (data.has("confirmDownload")) {
                    if (!(data.get("confirmDownload") instanceof Boolean enabled))
                        throw new IllegalArgumentException("Invalid download confirmation setting");
                    backup.confirmDownload = enabled;
                }
                if (data.has("pageInfoEntry")) {
                    Object enabled = data.get("pageInfoEntry");
                    if (!(enabled instanceof Boolean)) throw new IllegalArgumentException("备份中的网站控件入口设置无效");
                    backup.pageInfoEntry = (Boolean) enabled;
                }
                if (data.has("hideSearchHistory")) {
                    if (!(data.get("hideSearchHistory") instanceof Boolean enabled))
                        throw new IllegalArgumentException("备份中的历史搜索设置无效");
                    backup.hideSearchHistory = enabled;
                }
                if (data.has("appMenuEntry")) {
                    Object enabled = data.get("appMenuEntry");
                    if (!(enabled instanceof Boolean)) throw new IllegalArgumentException("备份中的右上角菜单入口设置无效");
                    backup.appMenuEntry = (Boolean) enabled;
                }
            }
        }
    }

    private static void parseScripts(Backup backup, JSONObject root) throws JSONException {
        JSONArray scripts = root.getJSONArray("scripts");
        if (scripts.length() > MAX_SCRIPTS) throw new IllegalArgumentException("备份超过 100 个脚本");
        java.util.Set<String> ids = new java.util.HashSet<>();
        java.util.Set<List<String>> identities = new java.util.HashSet<>();
        for (int i = 0; i < scripts.length(); i++) {
            JSONObject item = scripts.getJSONObject(i);
            String id = UUID.fromString(item.getString("id")).toString();
            Object source = item.get("source"), enabled = item.get("enabled");
            if (!(source instanceof String) || !(enabled instanceof Boolean)) {
                throw new IllegalArgumentException("备份中的脚本字段无效");
            }
            Object sourceUrl = item.has("sourceUrl") ? item.get("sourceUrl") : "";
            if (!(sourceUrl instanceof String)) throw new IllegalArgumentException("备份中的来源地址无效");
            Object updatedAt = item.has("updatedAt") ? item.get("updatedAt") : 0L;
            if (!(updatedAt instanceof Integer || updatedAt instanceof Long)
                    || ((Number) updatedAt).longValue() < 0 || ((Number) updatedAt).longValue() > 253402300799999L) {
                throw new IllegalArgumentException("备份中的更新时间无效");
            }
            Entry entry = new Entry(id, (String) source, (Boolean) enabled, (String) sourceUrl,
                    ((Number) updatedAt).longValue());
            if (!ids.add(id) || !identities.add(java.util.Arrays.asList(entry.script.name, entry.script.namespace))) {
                throw new IllegalArgumentException("备份中包含重复脚本");
            }
            backup.scripts.add(entry);
            backup.exclusions.put(id, parseExclusions(item.has("excludeMatch")
                    ? item.getJSONArray("excludeMatch") : new JSONArray()));
            try {
                backup.values.put(id, ScriptValues.validate(item.has("values")
                        ? item.getJSONObject("values") : new JSONObject()));
            } catch (Exception failure) { throw new IllegalArgumentException("备份中的脚本存储无效", failure); }
        }
        JSONObject policies = root.getJSONObject("policies");
        java.util.Iterator<String> keys = policies.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object enabled = policies.get(key);
            if (key.length() > 600 || !(key.equals("global") || key.equals(COOKIE_HTTP_ONLY)
                    || key.startsWith("site:") || key.startsWith("script:"))
                    || !(enabled instanceof Boolean)) {
                throw new IllegalArgumentException("备份中的设置无效");
            }
            // Strip sensitive HttpOnly cookie grants on backup restore; require explicit local opt-in.
            if (key.equals(COOKIE_HTTP_ONLY) || key.endsWith(":permission:cookieHttpOnly")) {
                if (Boolean.TRUE.equals(enabled)) backup.strippedHttpOnlyPermissions++;
                continue;
            }
            if (key.startsWith("script:")) {
                int secondColon = key.indexOf(':', 7);
                String targetScriptId = secondColon > 7 ? key.substring(7, secondColon) : "";
                if (!ids.contains(targetScriptId)) continue;
            }
            backup.policies.put(key, (Boolean) enabled);
        }
    }

    public static int validateBackup(String json) throws JSONException { return previewBackup(json).scriptCount; }

    public static BackupPreview previewBackup(String json) throws JSONException {
        Set<BackupArchive.Part> all = EnumSet.allOf(BackupArchive.Part.class);
        return new BackupPreview(parseBackup(json, all), all);
    }

    public static BackupPreview inspectBackup(InputStream input) throws JSONException, IOException {
        return previewBackup(input, EnumSet.allOf(BackupArchive.Part.class));
    }

    public static BackupPreview previewBackup(InputStream input, Set<BackupArchive.Part> selected) throws JSONException, IOException {
        requireSelection(selected);
        BackupArchive.Contents contents = BackupArchive.read(input);
        if (contents.legacy() != null) return new BackupPreview(parseBackup(contents.legacy(), selected), selected);
        Backup backup = new Backup();
        parseManifest(backup, contents.manifest());
        for (BackupArchive.Part part : selected) {
            String json = contents.sections().get(part);
            if (json == null) continue;
            JSONObject root = new JSONObject(json);
            if (!"chrome-enhancements-section".equals(root.get("format"))
                    || !Integer.valueOf(1).equals(root.get("version")) || !part.key.equals(root.get("section"))) {
                throw new IllegalArgumentException(part.title + "的备份格式或版本无效");
            }
            parseSection(backup, part, root.getJSONObject("data"));
        }
        return new BackupPreview(backup, selected);
    }

    private static void parseManifest(Backup backup, String manifestJson) {
        if (manifestJson == null || manifestJson.isEmpty()) return;
        try {
            JSONObject obj = new JSONObject(manifestJson);
            if (!"chromix-backup-manifest".equals(obj.optString("format"))) return;
            long exportedAt = obj.optLong("exportedAt", 0L);
            if (exportedAt > 0 && exportedAt <= 253402300799999L) backup.exportedAt = exportedAt;
            String ver = obj.optString("moduleVersion", "");
            if (ver.length() <= 64) backup.moduleVersion = ver;
        } catch (Exception ignored) { }
    }

    public synchronized int restore(String json) throws JSONException { return restore(previewBackup(json)); }

    public synchronized int restore(BackupPreview preview) throws JSONException {
        return restore(preview, preview.availableParts(), RestoreMode.REPLACE);
    }

    public synchronized int restore(BackupPreview preview, Set<BackupArchive.Part> chosenParts, RestoreMode mode) throws JSONException {
        requireSelection(chosenParts);
        Backup backup = preview.backup;
        boolean doScripts = backup.includesScripts && chosenParts.contains(BackupArchive.Part.USERSCRIPTS);
        boolean doAdblock = backup.adblock != null && chosenParts.contains(BackupArchive.Part.ADBLOCK);
        boolean doChrome = backup.disableWebRtc != null && chosenParts.contains(BackupArchive.Part.CHROME);
        if (!doScripts && !doAdblock && !doChrome) {
            throw new IllegalArgumentException("备份中没有所选的可恢复内容");
        }
        boolean merge = mode == RestoreMode.MERGE;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        boolean committed = false;
        AdBlockConfig nextAdblock = null;
        try {
            if (doScripts) {
                if (merge) {
                    mergeScriptsInTx(db, backup);
                } else {
                    db.delete("scripts", null, null);
                    // Preserve Chrome UI shortcut policies (ui:*) owned by the Chrome settings section.
                    db.delete("policy", "key NOT LIKE 'ui:%'", null);
                    db.delete("script_values", null, null);
                    db.delete("script_assets", null, null);
                    db.delete("script_rules", null, null);
                    for (Entry entry : backup.scripts) {
                        ContentValues row = new ContentValues(); row.put("id", entry.id);
                        row.put("source", entry.script.source); row.put("enabled", entry.enabled ? 1 : 0);
                        row.put("source_url", entry.sourceUrl);
                        row.put("updated_at", entry.updatedAt);
                        db.insertOrThrow("scripts", null, row);
                        writeValues(db, entry.id, backup.values.get(entry.id));
                        writeExclusions(db, entry.id, backup.exclusions.get(entry.id));
                    }
                    for (java.util.Map.Entry<String, Boolean> policy : backup.policies.entrySet()) {
                        writePolicyInTx(db, policy.getKey(), policy.getValue());
                    }
                }
            }
            if (doAdblock) {
                nextAdblock = merge
                        ? AdBlockConfig.merge(adBlockConfig(), backup.adblock)
                        : AdBlockConfig.replaceUserData(adBlockConfig(), backup.adblock);
                writeAdBlockInTx(db, nextAdblock);
            }
            if (doChrome) {
                writeModuleSettingInTx(db, "disableWebRtc", Boolean.toString(backup.disableWebRtc));
                if (backup.disableQuic != null) {
                    writeModuleSettingInTx(db, "disableQuic", Boolean.toString(backup.disableQuic));
                }
                if (backup.externalDownloader != null) {
                    writeModuleSettingInTx(db, "externalDownloader", DownloadRequest.packageName(backup.externalDownloader));
                }
                if (backup.externalDownloaderEnabled != null) {
                    writeModuleSettingInTx(db, "externalDownloaderEnabled", Boolean.toString(backup.externalDownloaderEnabled));
                }
                if (backup.pageInfoEntry != null) writePolicyInTx(db, PAGE_INFO_ENTRY, backup.pageInfoEntry);
                if (backup.hideSearchHistory != null) writePolicyInTx(db, HIDE_SEARCH_HISTORY, backup.hideSearchHistory);
                if (backup.confirmDownload != null) writePolicyInTx(db, CONFIRM_DOWNLOAD, backup.confirmDownload);
                if (backup.appMenuEntry != null) writePolicyInTx(db, APP_MENU_ENTRY, backup.appMenuEntry);
            }
            db.setTransactionSuccessful();
            committed = true;
        } finally {
            db.endTransaction();
            if (committed) {
                if (doAdblock) {
                    cachedAdBlockConfig = nextAdblock;
                    adBlockRevision.incrementAndGet();
                }
                if (doScripts) {
                    parsed.evictAll(); exclusions.clear(); valuesCache.evictAll(); invalidateEntries(); policyCache.clear();
                    valuesRevision++; scriptRevision.incrementAndGet();
                }
                if (doChrome) {
                    policyCache.clear();
                    cachedWebRtcBlocked = null;
                    cachedQuicDisabled = null;
                    cachedExternalDownloader = null;
                    cachedExternalDownloaderEnabled = null;
                }
            }
        }
        return doScripts ? backup.scripts.size() : 0;
    }

    private void mergeScriptsInTx(SQLiteDatabase db, Backup backup) throws JSONException {
        List<Entry> existing = all();
        java.util.Map<List<String>, Entry> byIdentity = new java.util.HashMap<>();
        java.util.Set<String> usedIds = new java.util.HashSet<>();
        for (Entry item : existing) {
            byIdentity.put(java.util.Arrays.asList(item.script.name, item.script.namespace), item);
            usedIds.add(item.id);
        }
        java.util.Map<String, String> idRemap = new java.util.HashMap<>();
        for (Entry incoming : backup.scripts) {
            List<String> identity = java.util.Arrays.asList(incoming.script.name, incoming.script.namespace);
            Entry matched = byIdentity.get(identity);
            String targetId;
            if (matched != null) {
                targetId = matched.id;
            } else {
                if (usedIds.size() >= MAX_SCRIPTS) throw new IllegalArgumentException("合并后超过 100 个脚本上限");
                targetId = usedIds.contains(incoming.id) ? UUID.randomUUID().toString() : incoming.id;
                usedIds.add(targetId);
            }
            idRemap.put(incoming.id, targetId);

            ContentValues row = new ContentValues();
            row.put("id", targetId);
            row.put("source", incoming.script.source);
            row.put("enabled", incoming.enabled ? 1 : 0);
            row.put("source_url", incoming.sourceUrl);
            row.put("updated_at", incoming.updatedAt);
            persistScript(db, row, matched);
            db.delete("script_assets", "script_id = ?", new String[]{targetId});

            // Merge script storage values (incoming keys overlay existing keys).
            JSONObject mergedValues = matched != null ? values(targetId) : new JSONObject();
            JSONObject incValues = backup.values.get(incoming.id);
            if (incValues != null) {
                java.util.Iterator<String> keys = incValues.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    mergedValues.put(k, incValues.get(k));
                }
            }
            try {
                writeValues(db, targetId, ScriptValues.validate(mergedValues));
            } catch (Exception failure) {
                throw new IllegalArgumentException("合并后脚本存储无效或超过限制", failure);
            }

            // Union custom exclusions.
            java.util.LinkedHashSet<String> mergedRules = new java.util.LinkedHashSet<>();
            if (matched != null) mergedRules.addAll(exclusions(targetId).rules);
            ScriptExclusions incExcl = backup.exclusions.get(incoming.id);
            if (incExcl != null) mergedRules.addAll(incExcl.rules);
            if (mergedRules.size() > ScriptExclusions.MAX_RULES) {
                throw new IllegalArgumentException("合并后排除规则数量超过限制");
            }
            writeExclusions(db, targetId, new ScriptExclusions(new ArrayList<>(mergedRules)));
        }
        for (java.util.Map.Entry<String, Boolean> pol : backup.policies.entrySet()) {
            String key = pol.getKey();
            if (key.startsWith("script:")) {
                int secondColon = key.indexOf(':', 7);
                if (secondColon <= 7) continue;
                String remapped = idRemap.get(key.substring(7, secondColon));
                if (remapped == null) continue;
                key = "script:" + remapped + key.substring(secondColon);
            }
            writePolicyInTx(db, key, pol.getValue());
        }
    }
}
