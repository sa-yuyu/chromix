// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.script.ScriptEarlyRuntime.Prepared;
import io.github.chromix.script.ScriptEarlyRuntime.Target;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.ScriptDevTools;
import org.json.JSONObject;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Per-connection registration and rollback. The connection owns target attachment and eviction. */
final class ScriptRegistrations {
    private final Map<String, Target> targets;
    private final java.util.function.Consumer<Target> evict;
    private final java.util.function.Supplier<String> anchorSource;

    ScriptRegistrations(Map<String, Target> targets, java.util.function.Consumer<Target> evict,
                        java.util.function.Supplier<String> anchorSource) {
        this.targets = targets;
        this.evict = evict;
        this.anchorSource = anchorSource;
    }

    CompletableFuture<JSONObject> addAnchor(Target target, ScriptDevTools cdp) throws Exception {
        return cdp.commandAsync(target.session, "Page.addScriptToEvaluateOnNewDocument", new JSONObject()
                .put("worldName", "ChromeUserscripts-document").put("source", anchorSource.get())
                .put("runImmediately", true), 10000, target.session.isEmpty());
    }

    void addMissing(Target target, ScriptDevTools cdp, Collection<Prepared> items, boolean initial) throws Exception {
        boolean closeOnTimeout = target.session.isEmpty();
        CompletableFuture<JSONObject> anchorFuture = null;
        List<String> missing = new ArrayList<>();
        List<CompletableFuture<JSONObject>> addFutures = new ArrayList<>();
        List<CompletableFuture<?>> wave3 = new ArrayList<>();
        if (target.anchorRegistration == null) {
            anchorFuture = addAnchor(target, cdp);
            wave3.add(anchorFuture);
        }
        for (Prepared item : items) {
            if (!target.session.isEmpty() && !item.entry.script.runsInSubframes()) continue;
            for (Prepared.Part part : missingParts(target, item, cdp)) {
                missing.add(part.key());
                var add = cdp.commandAsync(target.session, "Page.addScriptToEvaluateOnNewDocument",
                        parameters(item, part, initial), 10000, closeOnTimeout);
                addFutures.add(add);
                wave3.add(add);
            }
        }
        if (!wave3.isEmpty()) {
            try {
                CompletableFuture.allOf(wave3.toArray(new CompletableFuture<?>[0])).get(11, TimeUnit.SECONDS);
                if (anchorFuture != null) target.anchorRegistration = anchorFuture.get().getString("identifier");
                for (int i = 0; i < missing.size(); i++) {
                    target.registrations.put(missing.get(i), addFutures.get(i).get().getString("identifier"));
                }
            } catch (Exception failure) {
                if (anchorFuture != null && anchorFuture.isDone() && !anchorFuture.isCompletedExceptionally()) {
                    String id = anchorFuture.getNow(new JSONObject()).optString("identifier");
                    if (!id.isEmpty()) target.anchorRegistration = id;
                }
                for (int i = 0; i < missing.size(); i++) {
                    CompletableFuture<JSONObject> f = addFutures.get(i);
                    if (f.isDone() && !f.isCompletedExceptionally()) {
                        String id = f.getNow(new JSONObject()).optString("identifier");
                        if (!id.isEmpty()) target.registrations.put(missing.get(i), id);
                    }
                }
                if (targets.get(target.session) != target) return;
                if (!target.session.isEmpty() && CdpErrors.isAlreadyRemoved(failure)) {
                    evict.accept(target);
                    return;
                }
                if (target.session.isEmpty()) cdp.close("早期脚本初始化失败：" + CdpErrors.message(failure));
                throw failure;
            }
        }
    }

    static JSONObject parameters(Prepared item, Prepared.Part part, boolean initial) throws Exception {
        // An iframe can commit while its target is opening. Blink visits existing local frames
        // in the same named world, where the bootstrap already claims each document once.
        // Both the value initializer and its launch need the same policy.
        UserScript script = item.entry.script;
        boolean catchUp = initial && item.realm.equals("content") && script.runsInSubframes() && !script.earlyRuntime();
        JSONObject params = new JSONObject().put("source", part.source()).put("runImmediately", catchUp);
        if (item.realm.equals("content")) params.put("worldName", "ChromeUserscripts-" + item.entry.id);
        return params;
    }

    private List<Prepared.Part> missingParts(Target target, Prepared item, ScriptDevTools cdp) throws Exception {
        // Partial inheritance can leave a launch without its base. Reinstall both in order.
        if (target.registrations.containsKey(item.announce)) {
            if (item.baseSource == null || target.registrations.containsKey(item.key)) return List.of();
            removeRegistration(target, item.announce, cdp);
        }
        if (targets.get(target.session) != target) return List.of();
        List<Prepared.Part> parts = item.parts();
        return parts.size() == 2 && target.registrations.containsKey(item.key) ? parts.subList(1, 2) : parts;
    }

    boolean register(Target target, Prepared item, ScriptDevTools cdp, boolean initial) throws Exception {
        if (!target.session.isEmpty() && !item.entry.script.runsInSubframes()) return false;
        if (cdp == null || targets.get(target.session) != target) return false;
        try {
            List<Prepared.Part> missing = missingParts(target, item, cdp);
            for (Prepared.Part part : missing) {
                String id = cdp.command(target.session, "Page.addScriptToEvaluateOnNewDocument",
                        parameters(item, part, initial)).getString("identifier");
                target.registrations.put(part.key(), id);
            }
            return !missing.isEmpty();
        } catch (Exception failure) {
            if (targets.get(target.session) != target) return false; // Detaching removed this session's registrations.
            if (!target.session.isEmpty() && CdpErrors.isAlreadyRemoved(failure)) {
                evict.accept(target);
                return false;
            }
            if (target.session.isEmpty()) cdp.close("早期脚本注册失败：" + CdpErrors.message(failure));
            throw failure;
        }
    }

    void removeRegistration(Target target, String key, ScriptDevTools cdp) throws Exception {
        removeRegistration(target, key, cdp, false);
    }

    void removeRegistration(Target target, String key, ScriptDevTools cdp, boolean valuesOnly) throws Exception {
        String id = target.registrations.get(key);
        if (id == null || targets.get(target.session) != target) return;
        try {
            cdp.commandAsync(target.session, "Page.removeScriptToEvaluateOnNewDocument",
                    new JSONObject().put("identifier", id), 10000, target.session.isEmpty() && !valuesOnly)
                    .get(11, TimeUnit.SECONDS);
        } catch (Exception error) {
            if (targets.get(target.session) != target) return;
            // A busy renderer can also be handling a GM callback on this connection.
            // Keep the identifier until refresh retries the removal or confirms it is gone.
            if (valuesOnly && !cdp.isClosed() && (error instanceof TimeoutException
                    || error.getCause() instanceof ScriptDevTools.CommandTimeoutException)) throw error;
            if (!target.session.isEmpty() && CdpErrors.isGoneTarget(error)) {
                evict.accept(target);
                return;
            }
            if (!CdpErrors.isAlreadyRemoved(error) || CdpErrors.isGoneTarget(error)) {
                // Never install a replacement alongside a possibly live old registration.
                cdp.close();
                throw error;
            }
        }
        target.registrations.remove(key);
    }
}
