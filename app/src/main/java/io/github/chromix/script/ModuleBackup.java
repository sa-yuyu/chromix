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
                    .put("userscripts", store.scriptBackup()).put("adblock", store.adBlockConfig().toBackupJson())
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
                    case ADBLOCK -> store.adBlockConfig().toBackupJson();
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

    int restore(Backup backup, Set<BackupArchive.Part> chosenParts, RestoreMode mode) throws JSONException {
        requireSelection(chosenParts);
        boolean doScripts = backup.includesScripts && chosenParts.contains(BackupArchive.Part.USERSCRIPTS);
        boolean doAdblock = backup.adblock != null && chosenParts.contains(BackupArchive.Part.ADBLOCK);
        boolean doChrome = backup.disableWebRtc != null && chosenParts.contains(BackupArchive.Part.CHROME);
        if (!doScripts && !doAdblock && !doChrome) {
            throw new IllegalArgumentException("备份中没有所选的可恢复内容");
        }
        boolean merge = mode == RestoreMode.MERGE;
        SQLiteDatabase db = store.getWritableDatabase();
        db.beginTransaction();
        boolean committed = false;
        AdBlockConfig nextAdblock = null;
        try {
            if (doScripts) store.restoreScriptsInTx(db, backup, merge);
            if (doAdblock) {
                nextAdblock = merge
                        ? AdBlockConfig.merge(store.adBlockConfig(), backup.adblock)
                        : AdBlockConfig.replaceUserData(store.adBlockConfig(), backup.adblock);
                ModuleSettings.writeAdBlockInTx(db, nextAdblock);
            }
            if (doChrome) {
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
            db.setTransactionSuccessful();
            committed = true;
        } finally {
            db.endTransaction();
            if (committed) {
                if (doAdblock) {
                    settings.restoredAdBlock(nextAdblock);
                }
                store.restoredPolicies(doScripts, doChrome);
            }
        }
        return doScripts ? backup.scripts.size() : 0;
    }
}
