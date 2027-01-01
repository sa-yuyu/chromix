// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.database.sqlite.SQLiteDatabase;
import io.github.chromix.core.DownloadRequest;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

/** Only fields present in the selected section may overwrite local preferences. */
record ChromeBackup(Map<ChromeFlag, Boolean> flags, String downloader,
                    List<String> bottomMenuOrder,
                    Set<String> bottomMenuHidden) {
    static final String DOWNLOADER = "externalDownloader";

    static JSONObject export(ScriptStore store) throws JSONException {
        JSONObject data = store.bottomToolbarConfig().toJson();
        for (ChromeFlag flag : ChromeFlag.values()) data.put(flag.field, store.chrome(flag));
        return data.put(DOWNLOADER, store.externalDownloader());
    }

    static ChromeBackup parse(JSONObject data) throws JSONException {
        EnumMap<ChromeFlag, Boolean> flags = new EnumMap<>(ChromeFlag.class);
        for (ChromeFlag flag : ChromeFlag.values()) {
            if (flag != ChromeFlag.DISABLE_WEB_RTC && !data.has(flag.field)) continue;
            if (!(data.get(flag.field) instanceof Boolean value))
                throw new IllegalArgumentException("备份中的 Chrome 开关无效：" + flag.field);
            flags.put(flag, value);
        }
        String downloader = null;
        if (data.has(DOWNLOADER)) {
            if (!(data.get(DOWNLOADER) instanceof String target))
                throw new IllegalArgumentException("下载器设置必须是应用包名");
            downloader = DownloadRequest.packageName(target);
            flags.putIfAbsent(ChromeFlag.DOWNLOADER_ENABLED, !downloader.isEmpty());
        }
        List<String> bottomOrder = data.has(BottomToolbarConfig.BACKUP_ORDER)
                ? BottomToolbarConfig.parseKeysStrict(data.get(BottomToolbarConfig.BACKUP_ORDER), BottomToolbarConfig.BACKUP_ORDER) : null;
        Set<String> bottomHidden = data.has(BottomToolbarConfig.BACKUP_HIDDEN)
                ? Set.copyOf(BottomToolbarConfig.readHidden(data, BottomToolbarConfig.parseKeysStrict(
                        data.get(BottomToolbarConfig.BACKUP_HIDDEN), BottomToolbarConfig.BACKUP_HIDDEN))) : null;
        return new ChromeBackup(Map.copyOf(flags), downloader, bottomOrder, bottomHidden);
    }

    void restoreInTx(SQLiteDatabase db) throws JSONException {
        if (downloader != null) ModuleSettings.writeModuleSettingInTx(db, DOWNLOADER, downloader);
        flags.forEach((flag, enabled) -> {
            if (flag.policyKey == null) ModuleSettings.writeModuleSettingInTx(db, flag.field, enabled.toString());
            else ScriptPolicies.writePolicyInTx(db, flag.policyKey, enabled);
        });
        if (bottomMenuOrder != null || bottomMenuHidden != null) {
            BottomToolbarConfig current = ModuleSettings.readBottomToolbarInTx(db);
            BottomToolbarConfig merged = new BottomToolbarConfig(
                    bottomMenuOrder != null ? bottomMenuOrder : current.menuOrder(),
                    bottomMenuHidden != null ? bottomMenuHidden : current.menuHidden());
            ModuleSettings.writeModuleSettingInTx(db, ModuleSettings.BOTTOM_TOOLBAR_CONFIG, merged.toJson().toString());
        }
    }
}
