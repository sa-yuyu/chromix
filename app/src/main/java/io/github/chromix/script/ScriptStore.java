package io.github.chromix.script;

import io.github.chromix.script.ScriptBackupReader.Backup;

import io.github.chromix.core.RemoteUrls;

import io.github.chromix.adblock.AdBlockConfig;
import io.github.chromix.adblock.AdBlockPresets;
import io.github.chromix.adblock.AdBlockConfigStore;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.core.BackupArchive;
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
import java.util.Set;
import java.io.InputStream;
import java.io.IOException;

/** Stored only in Chrome's private data. Backups are explicit and imports are transactional. */
public final class ScriptStore extends SQLiteOpenHelper implements ChromeNetworkPolicy.PolicySource, AdBlockConfigStore {
    public static final int MAX_SCRIPTS = 100;
    public static final int MAX_BACKUP_BYTES = BackupArchive.MAX_BACKUP_BYTES;
    private final ScriptEntries entries = new ScriptEntries(this);
    private final ScriptPolicies policies = new ScriptPolicies(this);
    private final ScriptValueStore storage = new ScriptValueStore(this);
    private final java.util.concurrent.atomic.AtomicLong scriptRevision = new java.util.concurrent.atomic.AtomicLong();
    private final ModuleSettings settings = new ModuleSettings(this);
    private final ModuleBackup backups = new ModuleBackup(this, settings);
    long configurationRevision() { return scriptRevision.get() + valuesRevision(); }
    long scriptConfigurationRevision() { return scriptRevision.get(); }
    @Override
    public long adBlockRevision() { return settings.adBlockRevision(); }
    List<String> disabledSites(String id) { return policies.disabledSites(id); }

    @Override public synchronized void close() {
        invalidateScript(null);
        settings.invalidateChrome();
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
        public static Entry editBase(String id, String source, String sourceUrl, long updatedAt) {
            return new Entry(id, source, false, sourceUrl, updatedAt);
        }

        public boolean sameContent(Entry other) {
            return other != null && updatedAt == other.updatedAt && id.equals(other.id) && script.source.equals(other.script.source)
                    && sourceUrl.equals(other.sourceUrl);
        }
    }

    public ScriptStore(Context context) { this(context, "chrome_userscripts.db"); }

    /** A null name creates a private in-memory database for the built-in diagnostic run. */
    public ScriptStore(Context context, String name) {
        super(context.getApplicationContext() == null ? context : context.getApplicationContext(),
                name, null, 10);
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
        ModuleSettings.createModuleSettings(db);
        createValues(db);
        ScriptValueStore.createChanges(db);
        createRules(db);
    }
    @Override public void onUpgrade(SQLiteDatabase db, int before, int after) {
        if (before < 2) ModuleSettings.createModuleSettings(db);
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
                    ModuleSettings.writeAdBlockInTx(db, AdBlockConfig.fromStorage(config));
                }
            } catch (JSONException invalid) { throw new IllegalStateException("广告订阅配置无效", invalid); }
        }
        if (before < 10) ScriptValueStore.createChanges(db);
        if (before < 9) db.delete("module_settings", "section = ?", new String[]{"mcp"});
    }

    private static void createRules(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE script_rules (script_id TEXT PRIMARY KEY, exclude_match TEXT NOT NULL)");
    }

    public synchronized ScriptExclusions exclusions(String id) { return policies.exclusions(id); }

    synchronized void saveExclusions(String id, List<String> rules) {
        policies.saveExclusions(id, rules);
        scriptRevision.incrementAndGet();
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

    public List<String> legacyExcludedSites(String id) { return policies.legacyExcludedSites(id); }

    public boolean excluded(String id, String url) {
        String site = RemoteUrls.site(url);
        return !allowed("script:" + id + ":" + site) || exclusions(id).matches(url);
    }

    private static void createValues(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE script_values (script_id TEXT PRIMARY KEY, payload TEXT NOT NULL)");
        db.execSQL("CREATE TABLE script_assets (script_id TEXT PRIMARY KEY, source TEXT NOT NULL, payload TEXT NOT NULL)");
    }

    long valuesRevision() { return storage.revision(); }

    record ValueSnapshot(String text, long revision) {}

    // Bind this registration to the revision of the exact text it embeds.
    synchronized ValueSnapshot valueSnapshot(Entry entry) throws JSONException {
        return entry.script.usesValues ? new ValueSnapshot(storage.valuesText(entry.id), storage.revision())
                : new ValueSnapshot(null, -1);
    }

    synchronized ScriptValueStore.Registration registrationValues(Entry entry) throws JSONException {
        return entry.script.usesValues ? storage.registration(entry.id)
                : new ScriptValueStore.Registration(null, null, -1);
    }

    synchronized JSONObject values(String id) throws JSONException { return storage.values(id); }

    synchronized String valuesText(String id) throws JSONException { return storage.valuesText(id); }

    synchronized JSONObject changeValues(String id, JSONObject set, JSONArray remove) throws Exception {
        return storage.changeValues(id, set, remove);
    }

    synchronized String assetPayload(Entry entry) {
        return ScriptAssetCache.payload(getReadableDatabase(), entry);
    }

    JSONObject assets(Entry entry) throws JSONException {
        return ScriptAssetCache.decodeAssets(assetPayload(entry));
    }

    synchronized void cacheAssets(Entry entry, JSONObject assets) {
        if (!entry.sameContent(find(entry.id))) return;
        ScriptAssetCache.replace(getWritableDatabase(), entry, assets);
    }

    @Override public boolean webRtcBlocked() {
        return settings.webRtcBlocked();
    }

    public synchronized void setWebRtcBlocked(boolean blocked) {
        settings.setWebRtcBlocked(blocked);
    }

    @Override public boolean quicDisabled() {
        return settings.quicDisabled();
    }

    public synchronized void setQuicDisabled(boolean disabled) {
        settings.setQuicDisabled(disabled);
    }

    public String externalDownloader() {
        return settings.externalDownloader();
    }

    synchronized void setExternalDownloader(String target) {
        settings.setExternalDownloader(target);
    }

    public boolean externalDownloaderEnabled() {
        return settings.externalDownloaderEnabled();
    }

    synchronized void setExternalDownloaderEnabled(boolean enabled) {
        settings.setExternalDownloaderEnabled(enabled);
    }

    public synchronized void selectDownloader(String target, boolean enabled) {
        settings.selectDownloader(target, enabled);
        if (chromeListener != null) chromeListener.accept(ChromeFlag.DOWNLOADER_ENABLED);
    }

    public synchronized AdBlockConfig adBlockConfig() throws JSONException {
        return settings.adBlockConfig();
    }

    public synchronized void saveAdBlockConfig(AdBlockConfig config) throws JSONException {
        settings.saveAdBlockConfig(config);
        if (pageListener != null) pageListener.run();
    }

    @Override public synchronized void setAdBlockSiteEnabled(String site, boolean enabled) throws JSONException {
        settings.editAdBlock(latest -> latest.withSiteEnabled(site, enabled));
    }

    @Override public synchronized void updateAdBlockField(String field, Object value, String expected, java.util.function.BooleanSupplier active) throws JSONException {
        settings.editAdBlock(latest -> {
            if (expected != null && !expected.equals(latest.toJson().toString())) throw new IllegalStateException("广告配置已变化，请重新保存");
            if (!active.getAsBoolean()) throw new java.util.concurrent.CancellationException();
            return latest.withField(field, value);
        });
        if ("enabled".equals(field) && pageListener != null) pageListener.run();
    }

    public boolean chrome(ChromeFlag flag) {
        return flag.policyKey == null ? settings.flag(flag) : policies.policyValue(flag.policyKey, flag.defaultValue);
    }

    private Runnable pageListener;
    private java.util.function.Consumer<ChromeFlag> chromeListener;

    public synchronized void onPageFeaturesChanged(Runnable listener) {
        pageListener = listener;
    }

    public synchronized void onChromeChanged(java.util.function.Consumer<ChromeFlag> listener) {
        chromeListener = listener;
    }

    public synchronized void setChrome(ChromeFlag flag, boolean enabled) {
        if (flag.policyKey == null) settings.setFlag(flag, enabled);
        else policy(flag.policyKey, enabled);
        if (chromeListener != null) chromeListener.accept(flag);
    }

    public synchronized boolean pendingSearchEngineReset() {
        return settings.searchEngineResetRequest() != null;
    }

    public synchronized String searchEngineResetRequest() {
        return settings.searchEngineResetRequest();
    }

    public synchronized void scheduleSearchEngineReset() {
        settings.scheduleSearchEngineReset();
    }

    public synchronized boolean completeSearchEngineReset(String request) {
        return settings.completeSearchEngineReset(request);
    }

    public BottomToolbarConfig bottomToolbarConfig() {
        return settings.bottomToolbarConfig();
    }

    public synchronized void saveBottomToolbarConfig(BottomToolbarConfig config) throws JSONException {
        settings.saveBottomToolbarConfig(config);
    }

    public List<BottomToolbarConfig.CatalogEntry> bottomMenuCatalog() {
        return settings.bottomMenuCatalog();
    }

    public synchronized void updateBottomMenuCatalog(java.util.Map<String, String> entries, boolean incognito)
            throws JSONException {
        if (incognito) return;
        settings.updateBottomMenuCatalog(entries, false);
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

    public synchronized List<Entry> all() { return entries.all(); }
    public Entry find(String id) { return entries.find(id); }

    /** Keep each CursorWindow row small, including NULs and UTF-8 split across chunks.
     * Identifiers below are internal constants, never user input. Call under the store lock. */
    static String readLargeText(SQLiteDatabase db, String table, String column, String key, String id, int limit) {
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

    public synchronized Entry duplicate(UserScript script, String exceptId) {
        return entries.duplicate(script, exceptId);
    }

    public synchronized String save(String id, String source, boolean enabled) {
        Entry previous = id == null ? null : find(id);
        String saved = entries.save(id, source, enabled, previous == null ? "" : previous.sourceUrl);
        scriptRevision.incrementAndGet();
        return saved;
    }

    public static final class EditConflict extends IllegalStateException {
        EditConflict() { super("脚本已修改或删除，请重新打开编辑"); }
    }

    static boolean editedEnabled(Entry expected, Entry current) {
        if (expected == null) return true;
        if (!expected.sameContent(current)) throw new EditConflict();
        return current.enabled;
    }

    /** Check the editor's base and read the latest toggle under the same lock as online installs. */
    public synchronized String saveEdited(Entry expected, String source) {
        Entry current = expected == null ? null : find(expected.id);
        boolean enabled = editedEnabled(expected, current);
        return save(current == null ? null : current.id, source, enabled);
    }

    public synchronized String installOnline(Entry expected, String source, String origin) {
        return installOnline(expected, source, origin, null);
    }

    synchronized String installOnline(Entry expected, String source, String origin, String assets) {
        String id = entries.installOnline(expected, source, origin, assets);
        scriptRevision.incrementAndGet();
        return id;
    }

    public synchronized void enable(String id, boolean enabled) {
        entries.enable(id, enabled);
        scriptRevision.incrementAndGet();
    }

    public void delete(String id) { delete(id, false); }

    public DeletedScript deleteForUndo(String id) { return delete(id, true); }

    public final class DeletedScript implements AutoCloseable {
        private final ScriptDeletion deletion;

        private DeletedScript(ScriptDeletion deletion) { this.deletion = deletion; }

        public void restore() {
            synchronized (ScriptStore.this) {
                deletion.restore();
                invalidateScript(deletion.id);
            }
        }

        @Override public void close() {
            synchronized (ScriptStore.this) { deletion.close(); }
        }
    }

    private synchronized DeletedScript delete(String id, boolean allowUndo) {
        Entry entry = allowUndo ? find(id) : null;
        if (allowUndo && entry == null) throw new IllegalStateException("脚本已被删除");
        ScriptDeletion undo = entry == null ? null : new ScriptDeletion(this, entry);
        ScriptDeletion.delete(getWritableDatabase(), id, undo);
        invalidateScript(id);
        return undo == null ? null : new DeletedScript(undo);
    }

    // Only after delete, undo or restore commits. A null ID covers all scripts.
    private void invalidateScript(String id) {
        entries.invalidate(id);
        policies.invalidate(id);
        storage.invalidate(id);
        scriptRevision.incrementAndGet();
    }

    public boolean allowed(String key) {
        return policies.policyValue(key, true);
    }

    public static final String COOKIE_HTTP_ONLY = "permission:cookieHttpOnly";
    public static final String INCOGNITO_ENABLED = "permission:incognito";
    public static final String INCOGNITO_ADBLOCK = "permission:incognito:adblock";
    public static final String INCOGNITO_SCRIPTS = "permission:incognito:scripts";
    public static final String INCOGNITO_DOWNLOADER = "permission:incognito:downloader";

    public static boolean isIncognitoPolicyKey(String key) {
        return INCOGNITO_ENABLED.equals(key) || INCOGNITO_ADBLOCK.equals(key)
                || INCOGNITO_SCRIPTS.equals(key) || INCOGNITO_DOWNLOADER.equals(key);
    }

    public static String cookiePermission(String id) { return "script:" + id + ":permission:cookieHttpOnly"; }

    /** Sensitive permissions must never inherit the default-on site policy. */
    public boolean optedIn(String key) { return policies.policyValue(key, false); }

    public boolean cookieHttpOnly(String id) {
        return optedIn(COOKIE_HTTP_ONLY) && optedIn(cookiePermission(id));
    }

    public boolean incognitoEnabled() { return optedIn(INCOGNITO_ENABLED); }

    public boolean incognitoAdBlockSelected() { return allowed(INCOGNITO_ADBLOCK); }

    public boolean incognitoScriptsSelected() { return optedIn(INCOGNITO_SCRIPTS); }

    public boolean incognitoDownloaderSelected() { return optedIn(INCOGNITO_DOWNLOADER); }

    @Override public boolean incognitoAdBlock() {
        return incognitoEnabled() && incognitoAdBlockSelected();
    }

    public boolean incognitoScripts() {
        return incognitoEnabled() && incognitoScriptsSelected();
    }

    public boolean incognitoDownloader() {
        return incognitoEnabled() && incognitoDownloaderSelected();
    }

    public synchronized void policy(String key, boolean enabled) {
        policies.policy(key, enabled);
        if ("global".equals(key) && pageListener != null) pageListener.run();
        if (ScriptPolicies.isScriptPolicyKey(key)) scriptRevision.incrementAndGet();
    }

    public boolean runnable(Entry entry, String url) {
        String site = RemoteUrls.site(url);
        return !site.isEmpty() && entry.enabled && entry.script.limitations.isEmpty()
                && entry.script.matches(url) && allowed("global") && allowed("site:" + site)
                && !excluded(entry.id, url);
    }

    public synchronized String backup() throws JSONException { return backups.backup(); }

    public synchronized byte[] backup(Set<BackupArchive.Part> selected) throws JSONException, IOException {
        return backups.backup(selected);
    }

    public synchronized byte[] backup(Set<BackupArchive.Part> selected, SearchEngineBackup searchEngines)
            throws JSONException, IOException {
        return backups.backup(selected, searchEngines);
    }

    public synchronized void backupToFile(Set<BackupArchive.Part> selected, java.io.File target) throws JSONException, IOException {
        backups.backupToFile(selected, target);
    }

    public synchronized void backupToFile(Set<BackupArchive.Part> selected, SearchEngineBackup searchEngines,
                                          java.io.File target) throws JSONException, IOException {
        backups.backupToFile(selected, searchEngines, target);
    }

    static void requireSelection(Set<BackupArchive.Part> selected) {
        if (selected.isEmpty()) throw new IllegalArgumentException("请至少勾选一项备份内容");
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
        public final boolean includesSearchEngines;
        public final int searchEngineCount;
        public final int strippedHttpOnlyPermissions;
        public final int strippedIncognitoPermissions;
        public final int strippedTrustedSubscriptions;
        public final long exportedAt;
        public final String moduleVersion;
        private BackupPreview(Backup backup, Set<BackupArchive.Part> selected) {
            this.backup = backup;
            includesScripts = backup.scripts != null;
            scriptCount = includesScripts ? backup.scripts.size() : 0;
            includesAdBlock = backup.adblock != null;
            subscriptionCount = includesAdBlock ? backup.adblock.customSubscriptionCount : 0;
            customRuleCount = backup.customRuleCount;
            disabledSiteCount = backup.disabledSiteCount;
            includesChrome = backup.chrome != null;
            includesSearchEngines = backup.searchEngines != null;
            searchEngineCount = includesSearchEngines ? backup.searchEngines.size() : 0;
            strippedHttpOnlyPermissions = includesScripts ? backup.scripts.strippedHttpOnlyPermissions : 0;
            strippedIncognitoPermissions = includesScripts ? backup.scripts.strippedIncognitoPermissions : 0;
            strippedTrustedSubscriptions = backup.strippedTrustedSubscriptions;
            exportedAt = backup.exportedAt;
            moduleVersion = backup.moduleVersion;
            available = EnumSet.noneOf(BackupArchive.Part.class);
            if (includesScripts) available.add(BackupArchive.Part.USERSCRIPTS);
            if (includesAdBlock) available.add(BackupArchive.Part.ADBLOCK);
            if (includesChrome) available.add(BackupArchive.Part.CHROME);
            if (includesSearchEngines) available.add(BackupArchive.Part.SEARCH_ENGINES);
            missing = EnumSet.copyOf(selected);
            missing.removeAll(available);
            if (available.isEmpty()) {
                throw new IllegalArgumentException("备份中没有勾选的内容，请调整勾选项后重试");
            }
        }
        public SearchEngineBackup searchEngines() { return backup.searchEngines; }
        public EnumSet<BackupArchive.Part> availableParts() { return EnumSet.copyOf(available); }
        public String partDetail(BackupArchive.Part part) {
            return switch (part) {
                case USERSCRIPTS -> scriptCount + " 个脚本，含脚本数据与站点规则";
                case ADBLOCK -> subscriptionCount + " 个自定义订阅"
                        + (customRuleCount > 0 ? " · " + customRuleCount + " 条规则" : "")
                        + (disabledSiteCount > 0 ? " · " + disabledSiteCount + " 个站点例外" : "");
                case CHROME -> "WebRTC、QUIC、下载器与快捷入口";
                case SEARCH_ENGINES -> searchEngineCount + " 个自定义搜索引擎";
            };
        }
        public String contents() { return contents(available); }
        public String contents(Set<BackupArchive.Part> chosen) {
            List<String> parts = new ArrayList<>();
            if (includesScripts && chosen.contains(BackupArchive.Part.USERSCRIPTS)) parts.add("用户脚本（" + scriptCount + " 个）");
            if (includesAdBlock && chosen.contains(BackupArchive.Part.ADBLOCK)) parts.add("广告拦截（" + subscriptionCount + " 个自定义订阅）");
            if (includesChrome && chosen.contains(BackupArchive.Part.CHROME)) parts.add("Chrome 设置");
            if (includesSearchEngines && chosen.contains(BackupArchive.Part.SEARCH_ENGINES)) parts.add("自定义搜索引擎（" + searchEngineCount + " 个）");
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
            int incognito = chosen.contains(BackupArchive.Part.USERSCRIPTS) ? strippedIncognitoPermissions : 0;
            int trusted = chosen.contains(BackupArchive.Part.ADBLOCK) ? strippedTrustedSubscriptions : 0;
            if (httpOnly + incognito + trusted == 0) return "";
            List<String> items = new ArrayList<>();
            if (httpOnly > 0) items.add(httpOnly + " 项 HttpOnly Cookie 授权");
            if (incognito > 0) items.add(incognito + " 项无痕模式授权");
            if (trusted > 0) items.add(trusted + " 个受信任广告订阅标记");
            String joined = items.size() <= 2 ? String.join("与", items) : String.join("、", items);
            return "出于安全考虑，导入时已自动移除 " + joined + "；如需开启请在恢复后手动重新授权。";
        }
    }

    /** Parse selected sections completely before asking to replace data or writing anything. */
    public static int validateBackup(String json) throws JSONException { return previewBackup(json).scriptCount; }

    public static BackupPreview previewBackup(String json) throws JSONException {
        Set<BackupArchive.Part> all = EnumSet.allOf(BackupArchive.Part.class);
        return new BackupPreview(ScriptBackupReader.parseBackup(json, all), all);
    }

    public static BackupPreview inspectBackup(InputStream input) throws JSONException, IOException {
        return previewBackup(input, EnumSet.allOf(BackupArchive.Part.class));
    }

    public static BackupPreview previewBackup(InputStream input, Set<BackupArchive.Part> selected) throws JSONException, IOException {
        return new BackupPreview(ScriptBackupReader.read(input, selected), selected);
    }

    public synchronized int restore(String json) throws JSONException { return restore(previewBackup(json)); }

    public synchronized int restore(BackupPreview preview) throws JSONException {
        return restore(preview, preview.availableParts(), RestoreMode.REPLACE);
    }

    public synchronized int restore(BackupPreview preview, Set<BackupArchive.Part> chosenParts, RestoreMode mode) throws JSONException {
        int result = backups.restore(preview.backup, chosenParts, mode);
        if (pageListener != null) pageListener.run();
        return result;
    }

    void restoredPolicies(boolean doScripts, boolean doChrome) {
        if (doScripts) invalidateScript(null);
        if (doChrome) {
            if (!doScripts) policies.invalidatePolicies();
            settings.invalidateChrome();
        }
    }
}
