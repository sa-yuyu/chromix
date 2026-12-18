package io.github.chromix.script;

import io.github.chromix.script.ScriptBackupReader.Backup;

import io.github.chromix.core.RemoteUrls;

import io.github.chromix.adblock.AdBlockConfig;
import io.github.chromix.adblock.AdBlockPresets;
import io.github.chromix.adblock.AdBlockConfigStore;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.core.BackupArchive;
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
import java.util.Set;
import java.io.InputStream;
import java.io.IOException;
import java.util.UUID;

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
        ModuleSettings.createModuleSettings(db);
        createValues(db);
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

    synchronized JSONObject values(String id) throws JSONException { return storage.values(id); }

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
    }

    public synchronized AdBlockConfig adBlockConfig() throws JSONException {
        return settings.adBlockConfig();
    }

    public synchronized void saveAdBlockConfig(AdBlockConfig config) throws JSONException {
        settings.saveAdBlockConfig(config);
    }

    public synchronized void updateAdBlockField(String field, Object value, String expected, java.util.function.BooleanSupplier active) throws JSONException {
        settings.updateAdBlockField(field, value, expected, active);
    }

    public boolean chrome(ChromeFlag flag) {
        return flag.policyKey == null ? settings.flag(flag) : policies.policyValue(flag.policyKey, flag.defaultValue);
    }

    public synchronized void setChrome(ChromeFlag flag, boolean enabled) {
        if (flag.policyKey == null) settings.setFlag(flag, enabled);
        else policy(flag.policyKey, enabled);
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

    public static String cookiePermission(String id) { return "script:" + id + ":permission:cookieHttpOnly"; }

    /** Sensitive permissions must never inherit the default-on site policy. */
    public boolean optedIn(String key) { return policies.policyValue(key, false); }

    public boolean cookieHttpOnly(String id) {
        return optedIn(COOKIE_HTTP_ONLY) && optedIn(cookiePermission(id));
    }

    public synchronized void policy(String key, boolean enabled) {
        policies.policy(key, enabled);
        if (isScriptPolicyKey(key)) scriptRevision.incrementAndGet();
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

    public synchronized void backupToFile(Set<BackupArchive.Part> selected, java.io.File target) throws JSONException, IOException {
        backups.backupToFile(selected, target);
    }

    private static boolean isScriptPolicyKey(String key) {
        return key.equals("global") || key.equals(COOKIE_HTTP_ONLY)
                || key.startsWith("site:") || key.startsWith("script:");
    }

    static void requireSelection(Set<BackupArchive.Part> selected) {
        if (selected.isEmpty()) throw new IllegalArgumentException("请至少勾选一项备份内容");
    }

    JSONObject scriptBackup() throws JSONException {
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
            includesChrome = backup.chrome != null;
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
        return backups.restore(preview.backup, chosenParts, mode);
    }

    void restoreScriptsInTx(SQLiteDatabase db, Backup backup, boolean merge) throws JSONException {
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
                ScriptValueStore.writeValues(db, entry.id, backup.values.get(entry.id));
                ScriptPolicies.writeExclusions(db, entry.id, backup.exclusions.get(entry.id));
            }
            for (java.util.Map.Entry<String, Boolean> policy : backup.policies.entrySet()) {
                ScriptPolicies.writePolicyInTx(db, policy.getKey(), policy.getValue());
            }
        }
    }

    void restoredPolicies(boolean doScripts, boolean doChrome) {
        if (doScripts) invalidateScript(null);
        if (doChrome) {
            if (!doScripts) policies.invalidatePolicies();
            settings.invalidateChrome();
        }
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
            ScriptEntries.persistScript(db, row, matched);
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
                ScriptValueStore.writeValues(db, targetId, ScriptValues.validate(mergedValues));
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
            ScriptPolicies.writeExclusions(db, targetId, new ScriptExclusions(new ArrayList<>(mergedRules)));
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
            ScriptPolicies.writePolicyInTx(db, key, pol.getValue());
        }
    }
}
