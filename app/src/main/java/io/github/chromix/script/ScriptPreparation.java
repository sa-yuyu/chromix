// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.BuildConfig;
import io.github.chromix.core.ScriptSource;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.script.ScriptEarlyRuntime.Connection;
import io.github.chromix.script.ScriptEarlyRuntime.Prepared;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Builds registration sources outside the connection lock. Only the preparation worker publishes a load. */
final class ScriptPreparation {
    private final Connection connection;
    private final ScriptStore store;
    private final ScriptEngine engine;
    private final ScriptStartupCache startup;
    private final JSONObject platform;
    private volatile ScriptNetwork.Cancellation loading;

    ScriptPreparation(Connection connection, ScriptStore store, ScriptEngine engine,
            ScriptStartupCache startup, JSONObject platform) {
        this.connection = connection;
        this.store = store;
        this.engine = engine;
        this.startup = startup;
        this.platform = platform;
    }

    void cancel() {
        ScriptNetwork.Cancellation active = loading;
        if (active != null) active.abort();
    }

    static boolean unchanged(Prepared previous, ScriptStore.Entry entry, String policy, String values) {
        return previous != null && previous.entry.sameContent(entry)
                && policy.equals(previous.policy) && values.equals(previous.values);
    }

    String prepareScripts(long configRevision, Map<String, Prepared> existingById,
            Map<String, ScriptStore.Entry> selected, List<Prepared> toInstall, Set<String> failedIds) {
        String lastFailure = null;
        for (ScriptStore.Entry entry : selected.values()) {
            if (connection.disposed || configRevision != store.scriptConfigurationRevision()) break;
            try {
                ScriptExclusions exclusions = store.exclusions(entry.id);
                JSONObject policy = new JSONObject()
                        .put("excludeMatch", new JSONArray(exclusions.rules))
                        .put("disabledSites", new JSONArray(store.disabledSites(entry.id)));
                String policyText = policy.toString(), valuesText = store.values(entry.id).toString();
                Prepared previous = existingById.get(entry.id);
                if (unchanged(previous, entry, policyText, valuesText)) continue;
                Prepared item = new Prepared(entry);
                ScriptNetwork.Cancellation cancellation = new ScriptNetwork.Cancellation(); loading = cancellation;
                if (connection.disposed) { cancellation.abort(); break; }
                String prefix = startup.take(entry);
                JSONObject config = prefix == null ? engine.configuration(entry, cancellation)
                        : new JSONObject().put("values", store.values(entry.id));
                if (config.has("error")) throw new IllegalStateException(config.getString("error"));
                attachPolicyAndRegex(entry, config, exclusions, policy.getJSONArray("disabledSites"));
                item.policy = policyText; item.values = config.getJSONObject("values").toString();
                item.source = source(item, config, prefix, false, true);
                if (entry.script.autoWorld()) item.fallbackSource = source(item, config, prefix, true, true);
                if (connection.disposed || configRevision != store.scriptConfigurationRevision()) break;
                toInstall.add(item);
            } catch (Exception error) {
                failedIds.add(entry.id);
                lastFailure = "早期脚本准备失败：" + error.getMessage();
            } finally {
                loading = null;
            }
        }
        return lastFailure;
    }

    static void attachPolicyAndRegex(ScriptStore.Entry entry, JSONObject config,
            ScriptExclusions exclusions, JSONArray disabledSites) throws Exception {
        config.put("excludeMatch", new JSONArray(exclusions.rules))
                .put("disabledSites", disabledSites);
        if (entry.script.usesTld || exclusions.usesTld()) config.put("publicSuffixes", ScriptDomains.matchRules());
        Map<String, int[][]> patterns = entry.script.regexPrograms();
        patterns.putAll(exclusions.regexPrograms());
        config.put("regexPrograms", new JSONObject(patterns));
    }

    String source(Prepared item, JSONObject original, String prefix, boolean fallback, boolean earlyMode) throws Exception {
        JSONObject config = original;
        if (fallback) {
            boolean missedStart = item.entry.script.runAt.equals("document-start");
            boolean needsUnsafeWindow = item.entry.script.values("grant").contains("unsafeWindow");
            if (missedStart || needsUnsafeWindow) {
                config = new JSONObject(original.toString());
                config.put("environmentError", missedStart
                        ? "auto 已回退到隔离环境，但已错过 document-start；未执行脚本"
                        : "页面环境不可用；隔离环境不能提供真实 unsafeWindow");
            }
        }
        ScriptTemplates templates = connection.templates();
        String realm = fallback ? "content" : item.realm;
        String embedded = templates.runtime().replace("__CONFIG__", JSONObject.quote(item.key) + "," + JSONObject.quote(item.token)
                + ",[config]," + JSONObject.quote(BuildConfig.VERSION_NAME) + "," + ScriptSource.asciiJson(platform.toString())
                + ",{realm:" + JSONObject.quote(realm) + ",private:true,early:" + (!fallback && earlyMode)
                + ",waitForDom:true,deferInstall:true,wake:notifyNative}");
        return ScriptSource.requireAscii(templates.bootstrap().replace("__PAGE_WORLD__", String.valueOf(realm.equals("page")))
                .replace("__PLAIN_POPUP__", String.valueOf(item.entry.script.plainPopup()))
                .replace("__OPENED_WITH_OPENER__", String.valueOf(ScriptBrowser.openedWithOpener(connection.contents.get())))
                .replace("__PAGE_PRIM_KEY__", JSONObject.quote(connection.pagePrimKey))
                .replace("__PAGE_STAGE_SECRET__", JSONObject.quote(connection.pageStageSecret))
                .replace("__ANNOUNCE__", JSONObject.quote(fallback ? item.fallbackAnnounce : item.announce))
                .replace("__WAKE_BINDING__", JSONObject.quote(connection.wakeBinding))
                .replace("__URL_PATTERN__", templates.urlPattern()).replace("__RUNTIME__", embedded)
                .replace("__SCRIPT_CONFIG__", ScriptStartupCache.argument(prefix, config)));
    }
}
