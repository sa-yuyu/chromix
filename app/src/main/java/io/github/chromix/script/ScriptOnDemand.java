// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.BuildConfig;
import io.github.chromix.core.CdpClient;
import io.github.chromix.core.RemoteUrls;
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
        boolean popupPath = task.sameOriginPopup || entry.script.canRecoverPopup();
        if (!popupPath && connection.lateDispatched.getOrDefault(doc, Set.of()).contains(entry.id)) {
            done.accept(DeferredScript.Result.SUCCESS);
            return;
        }
        String dedupKey = entry.id;
        if (!sent.add(dedupKey)) {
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
                            sent.remove(dedupKey);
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
                        if (!announced) sent.remove(dedupKey);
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
                sent.remove(dedupKey);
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
                    if (result == DeferredScript.Result.NOT_SENT) sent.remove(dedupKey);
                    done.accept(result);
                }
            });
        } catch (Exception error) {
            sent.remove(dedupKey);
            done.accept(DeferredScript.Result.FAILED);
        }
    }

    void dispatchLateForSession(String session) {
        if (connection.disposed || !connection.needed()) return;
        for (ScriptFrames.Document doc : connection.frames.sessionDocuments(session)) {
            dispatchLate(doc);
        }
    }

    void dispatchLate(ScriptFrames.Document doc) {
        CdpClient cdp = connection.client;
        if (connection.disposed || doc == null || !doc.attached || !connection.needed()
                || cdp == null || cdp.isClosed() || connection.templates() == null) return;
        String url = doc.url;
        if (RemoteUrls.webUri(url) == null) return;
        ScriptEarlyRuntime.Target target = connection.targets.get(doc.session);
        if (target == null || !target.initialized) return;
        boolean isTop = doc == doc.top;
        if (!isTop && doc.top == null) return;
        ScriptFrames.Context defaultCtx = connection.frames.defaultContext(doc);
        Set<String> dispatched = connection.lateDispatched.computeIfAbsent(doc, ignored -> ConcurrentHashMap.newKeySet());
        for (ScriptStore.Entry entry : store.all()) {
            if (!entry.enabled || !entry.script.limitations.isEmpty() || entry.script.preRegisterBody()) continue;
            if (!isTop && !entry.script.runsInSubframes()) continue;
            if (isTop && entry.script.canRecoverPopup() && ScriptBrowser.openedWithOpener(connection.contents.get())) continue;
            if (!store.runnable(entry, url)) continue;
            boolean pageRealm = entry.script.pageWorld() || entry.script.autoWorld();
            if (pageRealm && (defaultCtx == null
                    || target.pagePrimRegistration == null
                    || target.pageRuntimeRegistration == null)) continue;
            if (!pageRealm && isTop && connection.onDemandSent.getOrDefault(doc, Set.of()).contains(entry.id)) continue;
            if (!dispatched.add(entry.id)) continue;
            try {
                if (pageRealm) {
                    transport.execute(() -> injectLatePage(doc, defaultCtx, entry, url, cdp, dispatched, isTop));
                } else {
                    transport.execute(() -> injectLateContent(doc, entry, url, cdp, dispatched, isTop));
                }
            } catch (RejectedExecutionException rejected) {
                dispatched.remove(entry.id);
            }
        }
    }

    private void injectLatePage(ScriptFrames.Document doc, ScriptFrames.Context defaultCtx,
            ScriptStore.Entry entry, String url, CdpClient cdp, Set<String> sent, boolean isTop) {
        boolean keepSent = false;
        try {
            if (connection.disposed || cdp != connection.client || cdp.isClosed()
                    || !connection.frames.live(defaultCtx) || !connection.stillRunnable(entry, url)) return;
            if (isTop && entry.script.canRecoverPopup() && doc.announced.contains(entry.id)) {
                keepSent = true;
                return;
            }
            ScriptStartupCache.CompiledPrefix prefix;
            try {
                prefix = connection.scripts.loadCompiledPrefix(entry, new ScriptNetwork.Cancellation());
            } catch (Exception failure) {
                keepSent = true;
                if (isTop) connection.recordLatePrepError(entry.id, url, failure);
                return;
            }
            if (connection.disposed || cdp != connection.client || cdp.isClosed()
                    || !connection.frames.live(defaultCtx) || !connection.stillRunnable(entry, url)) return;
            if (isTop && entry.script.canRecoverPopup() && doc.announced.contains(entry.id)) {
                keepSent = true;
                return;
            }
            ScriptExclusions exclusions = store.exclusions(entry.id);
            JSONArray disabledSites = new JSONArray(store.disabledSites(entry.id));
            JSONObject policy = new JSONObject()
                    .put("excludeMatch", new JSONArray(exclusions.rules))
                    .put("disabledSites", disabledSites);
            Prepared item = new Prepared(entry, "page");
            item.policy = policy.toString();
            if (entry.script.usesValues) {
                var snapshot = store.valueSnapshot(entry);
                item.values = snapshot.text();
                item.valuesRevision = snapshot.revision();
            }
            JSONObject config = new JSONObject();
            ScriptPreparation.attachPolicyAndRegex(entry, config, exclusions, disabledSites);
            config.put("isIncognito", connection.incognito);
            String source = connection.scripts.source(item, config, prefix.text(), false, false);
            item.values = null;
            if (connection.disposed || cdp != connection.client || cdp.isClosed()
                    || !connection.frames.live(defaultCtx) || !connection.stillRunnable(entry, url)) return;
            if (isTop && entry.script.canRecoverPopup() && doc.announced.contains(entry.id)) {
                keepSent = true;
                return;
            }
            JSONObject evaluation = new JSONObject()
                    .put("expression", source)
                    .put("allowUnsafeEvalBlockedByCSP", true);
            if (!defaultCtx.uniqueId.isEmpty()) evaluation.put("uniqueContextId", defaultCtx.uniqueId);
            else evaluation.put("contextId", defaultCtx.id);
            connection.announcements.onDemand(item);
            keepSent = true;
            cdp.commandAsync(defaultCtx.session, "Runtime.evaluate", evaluation, 10000, false);
        } catch (Exception ignored) {
            // Once dependency loading fails or evaluation is dispatched, avoid retry loops on this document.
        } finally {
            if (!keepSent) sent.remove(entry.id);
        }
    }

    private void injectLateContent(ScriptFrames.Document doc, ScriptStore.Entry entry,
            String url, CdpClient cdp, Set<String> sent, boolean isTop) {
        boolean keepSent = false;
        try {
            if (connection.disposed || cdp != connection.client || cdp.isClosed()
                    || !connection.frames.liveDocument(doc) || !connection.stillRunnable(entry, url)) return;
            ScriptStartupCache.CompiledPrefix prefix;
            try {
                prefix = connection.scripts.loadCompiledPrefix(entry, new ScriptNetwork.Cancellation());
            } catch (Exception failure) {
                keepSent = true;
                if (isTop) connection.recordLatePrepError(entry.id, url, failure);
                return;
            }
            if (connection.disposed || cdp != connection.client || cdp.isClosed()
                    || !connection.frames.liveDocument(doc) || !connection.stillRunnable(entry, url)) return;
            ScriptExclusions exclusions = store.exclusions(entry.id);
            JSONArray disabledSites = new JSONArray(store.disabledSites(entry.id));
            JSONObject policy = new JSONObject()
                    .put("excludeMatch", new JSONArray(exclusions.rules))
                    .put("disabledSites", disabledSites);
            Prepared item = new Prepared(entry, "content");
            item.policy = policy.toString();
            if (entry.script.usesValues) {
                var snapshot = store.valueSnapshot(entry);
                item.values = snapshot.text();
                item.valuesRevision = snapshot.revision();
            }
            JSONObject config = new JSONObject();
            ScriptPreparation.attachPolicyAndRegex(entry, config, exclusions, disabledSites);
            config.put("isIncognito", connection.incognito);
            String source = connection.scripts.source(item, config, prefix.text(), false, false);
            item.values = null;
            if (connection.disposed || cdp != connection.client || cdp.isClosed()
                    || !connection.frames.liveDocument(doc) || !connection.stillRunnable(entry, url)) return;
            int id = cdp.command(doc.session, "Page.createIsolatedWorld", new JSONObject()
                    .put("frameId", doc.id)
                    .put("worldName", "ChromeUserscripts-" + entry.id))
                    .getInt("executionContextId");
            ScriptFrames.Context isolated = connection.frames.context(doc.session, id);
            for (int retry = 0; isolated == null && retry < 10; retry++) {
                if (connection.disposed || cdp != connection.client || !connection.frames.liveDocument(doc)) return;
                Thread.sleep(10);
                isolated = connection.frames.context(doc.session, id);
            }
            if (connection.disposed || cdp != connection.client || isolated == null
                    || isolated.document != doc || !connection.frames.live(isolated)
                    || !connection.stillRunnable(entry, url)) return;
            JSONObject evaluation = new JSONObject()
                    .put("expression", source)
                    .put("allowUnsafeEvalBlockedByCSP", true);
            if (!isolated.uniqueId.isEmpty()) evaluation.put("uniqueContextId", isolated.uniqueId);
            else evaluation.put("contextId", id);
            connection.announcements.onDemand(item);
            keepSent = true;
            cdp.commandAsync(doc.session, "Runtime.evaluate", evaluation, 10000, false);
        } catch (Exception ignored) {
            // Once dependency loading fails or evaluation is dispatched, avoid retry loops on this document.
        } finally {
            if (!keepSent) sent.remove(entry.id);
        }
    }
}
