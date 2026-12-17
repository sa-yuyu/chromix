package io.github.chromix.script;

import android.database.sqlite.SQLiteDatabase;
import io.github.chromix.BuildConfig;
import io.github.chromix.adblock.AdBlockConfig;
import io.github.chromix.core.BackupArchive;
import io.github.chromix.core.DownloadRequest;
import io.github.chromix.script.ScriptBackupReader.Backup;
import io.github.chromix.script.ScriptStore.RestoreMode;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.EnumMap;
import java.util.Set;
import static io.github.chromix.script.ScriptStore.*;

/** Coordinates all selected sections in one transaction under ScriptStore's lock. */
final class ModuleBackup {
    private final ScriptStore store;
    private final ModuleSettings settings;

    ModuleBackup(ScriptStore store, ModuleSettings settings) {
        this.store = store;
        this.settings = settings;
    }

    String backup() throws JSONException {
        SQLiteDatabase db = store.getWritableDatabase();
        db.beginTransaction();
        try {
            String json = new JSONObject().put("format", "chrome-enhancements").put("version", 2)
                    .put("userscripts", store.scriptBackup()).put("adblock", settings.readAdBlockInTx(db).toBackupJson())
                    .put("chrome", store.chromeBackup()).toString(2);
            ScriptBackupReader.checkBackupSize(json);
            db.setTransactionSuccessful();
            return json;
        } finally { db.endTransaction(); }
    }

    byte[] backup(Set<BackupArchive.Part> selected) throws JSONException, IOException {
        java.util.Map<BackupArchive.Part, String> sections = collectBackupSections(selected);
        return BackupArchive.write(sections, buildManifest());
    }

    void backupToFile(Set<BackupArchive.Part> selected, java.io.File target) throws JSONException, IOException {
        java.util.Map<BackupArchive.Part, String> sections = collectBackupSections(selected);
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(target)) {
            BackupArchive.write(out, sections, buildManifest());
        }
    }

    private java.util.Map<BackupArchive.Part, String> collectBackupSections(Set<BackupArchive.Part> selected) throws JSONException {
        requireSelection(selected);
        java.util.Map<BackupArchive.Part, String> sections = new EnumMap<>(BackupArchive.Part.class);
        SQLiteDatabase db = store.getWritableDatabase();
        db.beginTransaction();
        try {
            for (BackupArchive.Part part : selected) {
                JSONObject data = switch (part) {
                    case USERSCRIPTS -> store.scriptBackup();
                    case ADBLOCK -> settings.readAdBlockInTx(db).toBackupJson();
                    case CHROME -> store.chromeBackup();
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

    private record RestorePlan(boolean scripts, AdBlockConfig adblock, boolean chrome, boolean merge) {}

    private RestorePlan plan(SQLiteDatabase db, Backup backup, Set<BackupArchive.Part> selected, RestoreMode mode)
            throws JSONException {
        boolean scripts = backup.includesScripts && selected.contains(BackupArchive.Part.USERSCRIPTS);
        boolean chrome = backup.disableWebRtc != null && selected.contains(BackupArchive.Part.CHROME);
        boolean merge = mode == RestoreMode.MERGE;
        AdBlockConfig adblock = null;
        if (backup.adblock != null && selected.contains(BackupArchive.Part.ADBLOCK)) {
            AdBlockConfig local = settings.readAdBlockInTx(db);
            adblock = merge ? AdBlockConfig.merge(local, backup.adblock)
                    : AdBlockConfig.replaceUserData(local, backup.adblock);
        }
        if (!scripts && adblock == null && !chrome)
            throw new IllegalArgumentException("备份中没有所选的可恢复内容");
        return new RestorePlan(scripts, adblock, chrome, merge);
    }

    int restore(Backup backup, Set<BackupArchive.Part> chosenParts, RestoreMode mode) throws JSONException {
        requireSelection(chosenParts);
        SQLiteDatabase db = store.getWritableDatabase();
        RestorePlan plan;
        db.beginTransaction();
        try {
            plan = plan(db, backup, chosenParts, mode);
            if (plan.scripts) store.restoreScriptsInTx(db, backup, plan.merge);
            if (plan.adblock != null) ModuleSettings.writeAdBlockInTx(db, plan.adblock);
            if (plan.chrome) restoreChrome(db, backup);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }

        if (plan.adblock != null) settings.publishAdBlock(plan.adblock);
        store.restoredPolicies(plan.scripts, plan.chrome);
        return plan.scripts ? backup.scripts.size() : 0;
    }

    private static void restoreChrome(SQLiteDatabase db, Backup backup) {
        ModuleSettings.writeModuleSettingInTx(db, "disableWebRtc", Boolean.toString(backup.disableWebRtc));
        if (backup.disableQuic != null) {
            ModuleSettings.writeModuleSettingInTx(db, "disableQuic", Boolean.toString(backup.disableQuic));
        }
        if (backup.externalDownloader != null) {
            ModuleSettings.writeModuleSettingInTx(db, "externalDownloader", DownloadRequest.packageName(backup.externalDownloader));
        }
        if (backup.externalDownloaderEnabled != null) {
            ModuleSettings.writeModuleSettingInTx(db, "externalDownloaderEnabled", Boolean.toString(backup.externalDownloaderEnabled));
        }
        if (backup.pageInfoEntry != null) writePolicyInTx(db, PAGE_INFO_ENTRY, backup.pageInfoEntry);
        if (backup.hideSearchHistory != null) writePolicyInTx(db, HIDE_SEARCH_HISTORY, backup.hideSearchHistory);
        if (backup.startupNewTab != null) writePolicyInTx(db, STARTUP_NEW_TAB, backup.startupNewTab);
        if (backup.keepStartupTabs != null) writePolicyInTx(db, KEEP_STARTUP_TABS, backup.keepStartupTabs);
        if (backup.plusHomepage != null) writePolicyInTx(db, PLUS_HOMEPAGE, backup.plusHomepage);
        if (backup.manualNtpShortcutsOnly != null)
            writePolicyInTx(db, MANUAL_NTP_SHORTCUTS_ONLY, backup.manualNtpShortcutsOnly);
        if (backup.confirmDownload != null) writePolicyInTx(db, CONFIRM_DOWNLOAD, backup.confirmDownload);
        if (backup.appMenuEntry != null) writePolicyInTx(db, APP_MENU_ENTRY, backup.appMenuEntry);
    }
}
