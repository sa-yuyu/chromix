// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.script.ScriptStore.Entry;
import io.github.chromix.adblock.AdBlockConfig;
import io.github.chromix.core.BackupArchive;
import io.github.chromix.core.DownloadRequest;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.io.InputStream;
import java.io.IOException;
import java.util.UUID;

/** Parses and validates all selected sections before a restore transaction starts. */
final class ScriptBackupReader {
    private ScriptBackupReader() {}

    static void checkBackupSize(String json) {
        if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > ScriptStore.MAX_BACKUP_BYTES) {
            throw new IllegalArgumentException("模块备份超过 64 MiB，请减少脚本或规则数据后重试");
        }
    }

    static final class Backup {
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
        Boolean startupNewTab;
        Boolean keepStartupTabs;
        Boolean plusHomepage;
        Boolean manualNtpShortcutsOnly;
        Boolean appMenuEntry;
        long exportedAt;
        String moduleVersion = "";
    }

    static Backup parseBackup(String json, Set<BackupArchive.Part> selected) throws JSONException {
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
                if (data.has("startupNewTab")) {
                    if (!(data.get("startupNewTab") instanceof Boolean enabled))
                        throw new IllegalArgumentException("备份中的启动时打开主页设置无效");
                    backup.startupNewTab = enabled;
                }
                if (data.has("plusHomepage")) {
                    if (!(data.get("plusHomepage") instanceof Boolean enabled))
                        throw new IllegalArgumentException("备份中的点按加号打开主页设置无效");
                    backup.plusHomepage = enabled;
                }
                if (data.has("manualNtpShortcutsOnly")) {
                    if (!(data.get("manualNtpShortcutsOnly") instanceof Boolean enabled))
                        throw new IllegalArgumentException("备份中的仅显示手动快捷方式设置无效");
                    backup.manualNtpShortcutsOnly = enabled;
                }
                if (data.has("keepStartupTabs")) {
                    if (!(data.get("keepStartupTabs") instanceof Boolean enabled))
                        throw new IllegalArgumentException("备份中的保留标签页设置无效");
                    backup.keepStartupTabs = enabled;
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
        if (scripts.length() > ScriptStore.MAX_SCRIPTS) throw new IllegalArgumentException("备份超过 100 个脚本");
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
            backup.exclusions.put(id, ScriptStore.parseExclusions(item.has("excludeMatch")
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
            if (key.length() > 600 || !(key.equals("global") || key.equals(ScriptStore.COOKIE_HTTP_ONLY)
                    || key.startsWith("site:") || key.startsWith("script:"))
                    || !(enabled instanceof Boolean)) {
                throw new IllegalArgumentException("备份中的设置无效");
            }
            // Strip sensitive HttpOnly cookie grants on backup restore; require explicit local opt-in.
            if (key.equals(ScriptStore.COOKIE_HTTP_ONLY) || key.endsWith(":permission:cookieHttpOnly")) {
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

    static Backup read(InputStream input, Set<BackupArchive.Part> selected) throws JSONException, IOException {
        ScriptStore.requireSelection(selected);
        BackupArchive.Contents contents = BackupArchive.read(input);
        if (contents.legacy() != null) return parseBackup(contents.legacy(), selected);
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
        return backup;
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
}
