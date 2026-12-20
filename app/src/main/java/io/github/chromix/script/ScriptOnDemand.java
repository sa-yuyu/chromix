// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.BuildConfig;
import io.github.chromix.core.CdpClient;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.script.ScriptEarlyRuntime.Connection;
import io.github.chromix.script.ScriptEarlyRuntime.Prepared;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Injects into the captured document. Only work that never crossed the send boundary can be retried. */
final class ScriptOnDemand {
    private final Connection connection;
    private final ExecutorService transport;
    private final JSONObject platform;
    private final ScriptStore store;

    ScriptOnDemand(Connection connection, ExecutorService transport, JSONObject platform, ScriptStore store) {
        this.connection = connection;
        this.transport = transport;
        this.platform = platform;
        this.store = store;
    }

    void injectContentNow(DeferredScript task, double timeOrigin, String url,
                          java.util.function.BooleanSupplier current, Consumer<DeferredScript.Result> done) {
        ScriptStore.Entry entry = task.entry;
        CdpClient cdp = connection.client;
        ScriptFrames.Document doc = connection.frames.mainDocument();
        if (connection.disposed || cdp == null || cdp.isClosed() || doc == null || !connection.frames.assignTopTimeOrigin(timeOrigin)) {
            done.accept(DeferredScript.Result.NOT_SENT);
            return;
        }
        Set<String> sent = connection.onDemandSent.computeIfAbsent(doc, ignored -> ConcurrentHashMap.newKeySet());
        if (!sent.add(entry.id)) {
            done.accept(DeferredScript.Result.SUCCESS);
            return;
        }
        if (task.sameOriginPopup && entry.script.plainPopup()) {
            try {
                String expression = PlainPopup.expression(task.config.metadata(), timeOrigin, url, BuildConfig.VERSION_NAME, platform, connection.incognito);
                transport.execute(() -> {
                    CompletableFuture<JSONObject> evaluation;
                    try {
                        if (connection.disposed || cdp != connection.client || !current.getAsBoolean()
                                || !connection.stillRunnable(entry, url) || connection.frames.mainDocument() != doc) {
                            sent.remove(entry.id);
                            done.accept(DeferredScript.Result.NOT_SENT);
                            return;
                        }
                        JSONObject args = new JSONObject().put("expression", expression).put("awaitPromise", true);
                        // BFCache and reconnect must not run the same body twice, even if the reply is lost.
                        if (!doc.announced.add(entry.id)) {
                            done.accept(DeferredScript.Result.SUCCESS);
                            return;
                        }
                        // Waiting for DOMContentLoaded must neither occupy a worker nor close the tab's root.
                        evaluation = cdp.commandAsync("", "Runtime.evaluate", args, 10000, false);
                    } catch (Exception ignored) {
                        boolean announced = doc.announced.contains(entry.id);
                        if (!announced) sent.remove(entry.id);
                        done.accept(announced ? DeferredScript.Result.FAILED : DeferredScript.Result.NOT_SENT);
                        return;
                    }
                    evaluation.whenComplete((reply, error) -> {
                        JSONObject value = reply == null ? null : reply.optJSONObject("result");
                        boolean ran = error == null && value != null && !reply.has("exceptionDetails")
                                && value.optBoolean("value");
                        done.accept(ran ? DeferredScript.Result.SUCCESS : DeferredScript.Result.FAILED);
                    });
                });
            } catch (Exception error) {
                sent.remove(entry.id);
                done.accept(DeferredScript.Result.FAILED);
            }
            return;
        }
        Prepared item = new Prepared(entry, "content");
        try {
            ScriptExclusions exclusions = store.exclusions(entry.id);
            item.values = task.config.values().text();
            item.valuesRevision = task.config.values().revision();
            JSONObject config = new JSONObject(task.config.metadata().toString());
            ScriptPreparation.attachPolicyAndRegex(entry, config, exclusions, new JSONArray(store.disabledSites(entry.id)));
            config.put("isIncognito", connection.incognito);
            item.source = connection.scripts.source(item, config, null, false, false);
            transport.execute(() -> {
                DeferredScript.Result result = DeferredScript.Result.NOT_SENT;
                try {
                    if (!current.getAsBoolean() || connection.disposed || cdp != connection.client || connection.frames.mainDocument() != doc) return;
                    int id = cdp.command("", "Page.createIsolatedWorld", new JSONObject()
                            .put("frameId", doc.id)
                            .put("worldName", "ChromeUserscripts-" + item.entry.id))
                            .getInt("executionContextId");
                    ScriptFrames.Context isolated = connection.frames.context("", id);
                    if (connection.disposed || cdp != connection.client || isolated == null || isolated.document != doc
                            || connection.frames.mainDocument() != doc) return;
                    String popup = entry.script.canRecoverPopup()
                            ? " && window === window.top && (window.opener || "
                                + ScriptBrowser.openedWithOpener(connection.contents.get()) + ")" : "";
                    String expression = "if(performance.timeOrigin===" + timeOrigin + popup + "){" + item.source + "\n;true}else{false}";
                    JSONObject evaluation = new JSONObject().put("expression", expression);
                    if (!isolated.uniqueId.isEmpty()) evaluation.put("uniqueContextId", isolated.uniqueId);
                    else evaluation.put("contextId", id);
                    if (!connection.stillRunnable(entry, url) || !current.getAsBoolean()) return;
                    // createIsolatedWorld is also a round trip past pre-parser connection.announcements.
                    // Do not race a page handle or a fallback already awaiting attachment.
                    if (entry.script.canRecoverPopup() && doc.announced.contains(entry.id)) {
                        result = DeferredScript.Result.SUCCESS;
                        return;
                    }
                    // The announcement cache needs only the identity and injected revision.
                    item.source = item.values = null;
                    connection.announcements.onDemand(item);
                    // Once evaluation starts, even a lost reply may have run the script.
                    result = DeferredScript.Result.FAILED;
                    JSONObject reply = cdp.command("", "Runtime.evaluate", evaluation);
                    if (!reply.has("exceptionDetails") && reply.getJSONObject("result").optBoolean("value")) {
                        result = DeferredScript.Result.SUCCESS;
                    }
                } catch (Exception ignored) {
                    // The send boundary above determines whether a retry is safe.
                } finally {
                    if (result == DeferredScript.Result.NOT_SENT) sent.remove(entry.id);
                    done.accept(result);
                }
            });
        } catch (Exception error) {
            sent.remove(entry.id);
            done.accept(DeferredScript.Result.FAILED);
        }
    }
}
