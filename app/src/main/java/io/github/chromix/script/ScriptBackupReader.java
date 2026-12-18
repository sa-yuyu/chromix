// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.adblock.AdBlockConfig;
import io.github.chromix.core.BackupArchive;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.Set;
import java.io.InputStream;
import java.io.IOException;

/** Parses and validates all selected sections before a restore transaction starts. */
final class ScriptBackupReader {
    private ScriptBackupReader() {}

    static void checkBackupSize(String json) {
        if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > ScriptStore.MAX_BACKUP_BYTES) {
            throw new IllegalArgumentException("模块备份超过 64 MiB，请减少脚本或规则数据后重试");
        }
    }

    static final class Backup {
        ScriptBackup scripts;
        int strippedTrustedSubscriptions;
        AdBlockConfig adblock;
        int customRuleCount;
        int disabledSiteCount;
        ChromeBackup chrome;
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
            case USERSCRIPTS -> backup.scripts = ScriptBackup.parse(data);
            case ADBLOCK -> {
                backup.adblock = AdBlockConfig.parseForBackup(data);
                backup.strippedTrustedSubscriptions += backup.adblock.strippedTrustedSubscriptions;
                backup.customRuleCount = AdBlockConfig.countRuleLines(data.optString("customRules"));
                JSONArray sites = data.optJSONArray("disabledSites");
                backup.disabledSiteCount = sites == null ? 0 : sites.length();
            }
            case CHROME -> backup.chrome = ChromeBackup.parse(data);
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
