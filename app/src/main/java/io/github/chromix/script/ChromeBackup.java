// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.database.sqlite.SQLiteDatabase;
import io.github.chromix.core.DownloadRequest;
import java.util.EnumMap;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/** Only fields present in the selected section may overwrite local preferences. */
record ChromeBackup(Map<ChromeFlag, Boolean> flags, String downloader) {
    static final String DOWNLOADER = "externalDownloader";

    static JSONObject export(ScriptStore store) throws JSONException {
        JSONObject data = new JSONObject();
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
        return new ChromeBackup(Map.copyOf(flags), downloader);
    }

    void restoreInTx(SQLiteDatabase db) {
        if (downloader != null) ModuleSettings.writeModuleSettingInTx(db, DOWNLOADER, downloader);
        flags.forEach((flag, enabled) -> {
            if (flag.policyKey == null) ModuleSettings.writeModuleSettingInTx(db, flag.field, enabled.toString());
            else ScriptPolicies.writePolicyInTx(db, flag.policyKey, enabled);
        });
    }
}
