package io.github.chromix.script;

import android.database.sqlite.SQLiteDatabase;
import io.github.chromix.BuildConfig;
import io.github.chromix.adblock.AdBlockConfig;
import io.github.chromix.core.BackupArchive;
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
                    .put("userscripts", ScriptBackup.export(db)).put("adblock", settings.readAdBlockInTx(db).toBackupJson())
                    .put("chrome", ChromeBackup.export(store)).toString(2);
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
                    case USERSCRIPTS -> ScriptBackup.export(db);
                    case ADBLOCK -> settings.readAdBlockInTx(db).toBackupJson();
                    case CHROME -> ChromeBackup.export(store);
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
        boolean scripts = backup.scripts != null && selected.contains(BackupArchive.Part.USERSCRIPTS);
        boolean chrome = backup.chrome != null && selected.contains(BackupArchive.Part.CHROME);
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
            if (plan.scripts) backup.scripts.restoreInTx(db, plan.merge);
            if (plan.adblock != null) ModuleSettings.writeAdBlockInTx(db, plan.adblock);
            if (plan.chrome) backup.chrome.restoreInTx(db);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }

        if (plan.adblock != null) settings.publishAdBlock(plan.adblock);
        store.restoredPolicies(plan.scripts, plan.chrome);
        return plan.scripts ? backup.scripts.size() : 0;
    }
}
