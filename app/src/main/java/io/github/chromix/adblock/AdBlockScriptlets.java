// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.RemoteUrls;



import io.github.chromix.core.ScriptSource;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.ScriptDevTools;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Advertising registrations only. Mutable state runs on the owning session queue; no native bridge. */
final class AdBlockScriptlets {
    private final ScriptDevTools cdp;
    private final Supplier<AdBlockEngine> engine;
    private final Supplier<JSONObject> config;
    private final Executor loop;
    private final String bootstrap;
    private final String session;
    private String key;
    private String world = "ChromeAdblockScriptlets_" + UUID.randomUUID().toString().replace("-", "");
    private final List<String> registrations = new ArrayList<>();
    private final Map<String, NativeDevToolsBridge.ScriptSpec> activeSpecs = new LinkedHashMap<>();
    private final Map<String, CompletableFuture<Void>> framePrograms = new HashMap<>();
    private final Runnable onRefreshed;
    private final Map<String, Integer> contexts = new LinkedHashMap<>();
    private final Map<String, Integer> attempts = new HashMap<>();
    private final Set<String> inspected = new HashSet<>(), inspecting = new HashSet<>();
    private AdBlockEngine previousEngine;
    private JSONObject previousConfig;
    private String activeHost = "", activeUrl = "", queuedUrl;
    private boolean hasRegisteredPrograms;
    private String registeredMain = "", registeredIsolated = "", registeredConfigKey = "";
    private CompletableFuture<Void> operation = CompletableFuture.completedFuture(null);
    private CompletableFuture<Void> queuedFuture = null;
    private boolean stopped, detached, busy;
    volatile boolean ready;
    volatile long documents, errors;
    volatile String failure = "", status = "Scriptlet 尚未注册";

    AdBlockScriptlets(ScriptDevTools cdp, Supplier<AdBlockEngine> engine, Supplier<JSONObject> config,
                     Executor loop) throws Exception {
        this(cdp, engine, config, loop, "", null);
    }
    AdBlockScriptlets(ScriptDevTools cdp, Supplier<AdBlockEngine> engine, Supplier<JSONObject> config,
                     Executor loop, String session) throws Exception {
        this(cdp, engine, config, loop, session, null);
    }
    AdBlockScriptlets(ScriptDevTools cdp, Supplier<AdBlockEngine> engine, Supplier<JSONObject> config,
                     Executor loop, String session, Runnable onRefreshed) throws Exception {
        this.cdp = cdp; this.engine = engine; this.config = config; this.loop = loop;
        this.session = session;
        this.onRefreshed = onRefreshed;
        String template = AdBlockEngine.resource("scriptlet-bootstrap.js");
        bootstrap = io.github.chromix.BuildConfig.DEBUG ? DebugFilterRules.instrument(template) : template;
    }

    static Map<String, NativeDevToolsBridge.ScriptSpec> filterInheritedSpecs(
            Map<String, NativeDevToolsBridge.ScriptSpec> parentSpecs,
            Map<String, String> inherited) {
        Map<String, NativeDevToolsBridge.ScriptSpec> out = new LinkedHashMap<>();
        if (parentSpecs == null || inherited == null) return out;
        parentSpecs.forEach((name, spec) -> {
            String id = inherited.get(name);
            if (id != null && !id.isEmpty()) out.put(name, spec);
        });
        return out;
    }

    static Map<String, NativeDevToolsBridge.ScriptSpec> selectMissingFrameSpecs(
            Map<String, NativeDevToolsBridge.ScriptSpec> parentFrameSpecs,
            boolean mainMatchesReady,
            String activeMainHost,
            Set<String> existingFrameHosts,
            int maxFramePrograms) {
        Map<String, NativeDevToolsBridge.ScriptSpec> out = new LinkedHashMap<>();
        if (parentFrameSpecs == null || parentFrameSpecs.isEmpty()) return out;
        int currentCount = existingFrameHosts == null ? 0 : existingFrameHosts.size();
        for (Map.Entry<String, NativeDevToolsBridge.ScriptSpec> entry : parentFrameSpecs.entrySet()) {
            String name = entry.getKey();
            if (name == null || !name.startsWith("adblock:frame:")) continue;
            String host = normalizeHost(name.substring("adblock:frame:".length()));
            if (host.isEmpty()) continue;
            if (mainMatchesReady && host.equals(normalizeHost(activeMainHost))) continue;
            if (existingFrameHosts != null && existingFrameHosts.contains(host)) continue;
            if (currentCount + out.size() >= maxFramePrograms) break;
            out.put(name, entry.getValue());
        }
        return out;
    }

    List<NativeDevToolsBridge.ScriptSpec> currentSpecs() { return new ArrayList<>(activeSpecs.values()); }

    Map<String, NativeDevToolsBridge.ScriptSpec> frameSpecsSnapshot() {
        Map<String, NativeDevToolsBridge.ScriptSpec> out = new LinkedHashMap<>();
        activeSpecs.forEach((name, spec) -> {
            if (name.startsWith("adblock:frame:")) out.put(name, spec);
        });
        return out;
    }

    boolean hasFrameHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String normalized = normalizeHost(host);
        return matchesHost(normalized) || (ready && !busy && previousEngine == engine.get()
                && previousConfig == config.get() && frameRegistered(framePrograms.get(normalized),
                activeSpecs.containsKey("adblock:frame:" + normalized)));
    }

    // A pending entry deduplicates registration, but cannot release a second navigation.
    static boolean frameRegistered(CompletableFuture<Void> registration, boolean hasSpec) {
        return hasSpec && registration != null && registration.isDone() && !registration.isCompletedExceptionally();
    }

    static boolean completeWorlds(Set<String> expected, Set<String> confirmed) {
        for (String name : expected) {
            if (!name.startsWith("adblock:frame:") && !confirmed.contains(name)) return false;
        }
        return true;
    }

    boolean adoptInherited(Map<String, String> inherited, AdBlockScriptlets parent) {
        if (inherited == null || parent == null) return false;
        // Even rejected snapshots own registrations in this session. Remove those on refresh.
        inherited.forEach((name, id) -> {
            if (name.startsWith("adblock:") && id != null && !id.isEmpty()) registrations.add(id);
        });
        AdBlockEngine selected = engine.get(); JSONObject settings = config.get();
        if (parent.stopped || !parent.ready || parent.busy || parent.key == null
                || selected != parent.previousEngine || settings != parent.previousConfig) return false;
        Map<String, NativeDevToolsBridge.ScriptSpec> confirmed = filterInheritedSpecs(parent.activeSpecs, inherited);
        if (!completeWorlds(parent.activeSpecs.keySet(), confirmed.keySet())
                || confirmed.size() != registrations.size()) return false;
        for (String name : confirmed.keySet()) {
            if (name.startsWith("adblock:frame:")) {
                framePrograms.put(name.substring("adblock:frame:".length()), CompletableFuture.completedFuture(null));
            }
        }
        previousEngine = selected;
        previousConfig = settings;
        activeHost = parent.activeHost; activeUrl = parent.activeUrl;
        hasRegisteredPrograms = parent.hasRegisteredPrograms;
        registeredHost = parent.registeredHost;
        registeredMain = parent.registeredMain;
        registeredIsolated = parent.registeredIsolated;
        registeredConfigKey = parent.registeredConfigKey;
        key = parent.key;
        world = parent.world;
        activeSpecs.clear();
        activeSpecs.putAll(confirmed);
        ready = true;
        failure = "";
        status = registrations.isEmpty() ? "没有适用的 Scriptlet 规则" : "已原生继承 · 等待新文档执行";
        return true;
    }
    void tick() {
        if (stopped) return;
        if (!busy && (previousEngine != engine.get() || previousConfig != config.get())) refresh();
        if (!ready || busy || registrations.isEmpty()) return;
        String generation = key;
        for (String unique : new ArrayList<>(contexts.keySet())) {
            if (inspected.contains(unique) || attempts.getOrDefault(unique, 0) >= 5 || !inspecting.add(unique)) continue;
            attempts.merge(unique, 1, Integer::sum);
            cdp.commandAsync(session, "Runtime.evaluate", json("uniqueContextId", unique,
                    "expression", "globalThis[" + JSONObject.quote(generation) + "] || null",
                    "returnByValue", true, "silent", true), 2000, false).whenCompleteAsync((response, error) -> {
                if (!generation.equals(key)) return;
                inspecting.remove(unique);
                if (stopped || !contexts.containsKey(unique) || error != null) return;
                JSONObject result = response.optJSONObject("result"), value = result == null ? null : result.optJSONObject("value");
                if (value == null || !"done".equals(value.optString("state"))) return;
                inspected.add(unique);
                documents++; errors += Math.max(0, value.optInt("errors"));
                status = errors > 0 ? "Scriptlet 同步调用有异常" : "已观察 " + documents + " 个文档执行";
            }, loop);
        }
    }
    private static String normalizeHost(String host) {
        return host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
    }

    boolean matchesHost(String host) {
        AdBlockEngine selected = engine.get();
        JSONObject settings = config.get();
        boolean perHost = selected != null;
        return ready && !busy && previousEngine == selected && previousConfig == settings
                && (!perHost || normalizeHost(host).equals(activeHost));
    }

    CompletableFuture<Void> refresh() {
        return refreshForUrl(activeUrl);
    }

    static String configSignature(JSONObject settings) {
        if (settings == null || !settings.optBoolean("enabled")) return "disabled";
        JSONArray sites = settings.optJSONArray("disabledSites");
        return "enabled:" + (sites == null ? "[]" : sites.toString());
    }

    static boolean canReuseRegistrations(boolean hasRegistered, String prevMain, String prevIsolated, String prevConfigKey,
                                         String nextMain, String nextIsolated, String nextConfigKey,
                                         int currentRegistrations) {
        if (!hasRegistered) return false;
        if (!prevMain.equals(nextMain) || !prevIsolated.equals(nextIsolated)) return false;
        boolean bothEmpty = nextMain.isEmpty() && nextIsolated.isEmpty();
        if (bothEmpty) return currentRegistrations == 0;
        return prevConfigKey.equals(nextConfigKey) && currentRegistrations > 0;
    }

    CompletableFuture<Void> refreshForUrl(String url) {
        return refreshForUrl(url, null);
    }

    CompletableFuture<Void> refreshForUrl(String url, Runnable onMainWritten) {
        String targetHost = RemoteUrls.site(url);
        if (stopped) return operation;
        if (matchesHost(targetHost)) return CompletableFuture.completedFuture(null);
        if (busy) {
            if (targetHost.equals(activeHost) && previousEngine == engine.get() && previousConfig == config.get()) {
                return operation;
            }
            queuedUrl = url;
            if (queuedFuture == null) queuedFuture = new CompletableFuture<>();
            return queuedFuture;
        }
        AdBlockEngine selected = engine.get(); JSONObject settings = config.get();
        AdBlockEngine priorEngine = previousEngine;
        JSONObject priorConfig = previousConfig;
        previousEngine = selected; previousConfig = settings;
        activeHost = targetHost; activeUrl = url; queuedUrl = null;
        busy = true; ready = false; failure = "";
        if (!hasRegisteredPrograms) status = "正在注册 Scriptlet";
        CompletableFuture<JSONObject> programFuture = selected != null && settings != null && settings.optBoolean("enabled")
                ? selected.scriptletsForUrl(url)
                : CompletableFuture.completedFuture(new JSONObject());
        String nextConfigKey = configSignature(settings);
        boolean[] reused = {false};
        CompletableFuture<Void> chain = programFuture.thenComposeAsync(programs -> {
            if (stopped || selected != engine.get() || settings != config.get() || !targetHost.equals(activeHost)) {
                return CompletableFuture.completedFuture(null);
            }
            boolean enabled = programs != null && settings != null && settings.optBoolean("enabled");
            String nextMain = enabled ? programs.optString("MAIN") : "";
            String nextIsolated = enabled ? programs.optString("ISOLATED") : "";
            if (priorEngine == selected && priorConfig == settings && nextConfigKey.equals(registeredConfigKey)
                    && (nextMain.isEmpty() || targetHost.equals(registeredHost))
                    && canReuseRegistrations(hasRegisteredPrograms, registeredMain, registeredIsolated, registeredConfigKey,
                    nextMain, nextIsolated, nextConfigKey, registrations.size())) {
                reused[0] = true;
                registeredConfigKey = nextConfigKey;
                return CompletableFuture.completedFuture(null);
            }
            hasRegisteredPrograms = false;
            registeredMain = "";
            registeredIsolated = "";
            registeredConfigKey = "";
            key = "__adblockScriptlets_" + UUID.randomUUID().toString().replace("-", "");
            attempts.clear(); inspected.clear(); inspecting.clear();
            activeSpecs.clear();
            framePrograms.clear();
            status = "正在注册 Scriptlet";
            // Chrome can defer renderer replies until navigation resumes. The CDP writer
            // preserves remove/add order even when the acknowledgements arrive later.
            boolean releaseOnWrite = onMainWritten != null && !nextMain.isEmpty() && nextIsolated.isEmpty();
            CompletableFuture<Void> removed = removeRegistrations();
            CompletableFuture<Void> reg = releaseOnWrite ? CompletableFuture.completedFuture(null) : removed;
            if (enabled) {
                for (String target : List.of("MAIN", "ISOLATED")) {
                    String program = target.equals("MAIN") ? nextMain : nextIsolated;
                    if (program.isEmpty()) continue;
                    reg = reg.thenComposeAsync(ignored -> {
                        if (stopped || selected != engine.get() || settings != config.get() || !targetHost.equals(activeHost)) {
                            return CompletableFuture.completedFuture(null);
                        }
                        String wrapped = wrap(program, settings, targetHost);
                        String worldName = target.equals("ISOLATED") ? world : "";
                        JSONObject params = json("source", wrapped, "runImmediately", false);
                        if (!worldName.isEmpty()) put(params, "worldName", worldName);
                        return cdp.commandAsync(session, "Page.addScriptToEvaluateOnNewDocument", params, 15000, false,
                                        releaseOnWrite ? onMainWritten : null)
                                .thenAcceptAsync(response -> {
                                    if (detached) return;
                                    String id = response.optString("identifier");
                                    if (id.isEmpty()) {
                                        if (session.isEmpty()) cdp.close("Scriptlet 注册未获确认");
                                        throw new IllegalStateException("Scriptlet 注册未获确认");
                                    }
                                    registrations.add(id);
                                    activeSpecs.put("adblock:" + target, new NativeDevToolsBridge.ScriptSpec("adblock:" + target, wrapped, worldName));
                                }, loop);
                    }, loop);
                }
            }
            return CompletableFuture.allOf(removed, reg).thenRunAsync(() -> {
                if (!stopped && !detached && selected == engine.get() && settings == config.get() && targetHost.equals(activeHost)) {
                    hasRegisteredPrograms = true;
                    registeredHost = targetHost;
                    registeredMain = nextMain;
                    registeredIsolated = nextIsolated;
                    registeredConfigKey = nextConfigKey;
                }
            }, loop);
        }, loop);
        operation = chain.handleAsync((ignored, error) -> {
            if (error == null || detached) return CompletableFuture.<Void>completedFuture(null);
            hasRegisteredPrograms = false;
            registeredMain = "";
            registeredIsolated = "";
            registeredConfigKey = "";
            activeSpecs.clear();
            failure = AdBlockService.message(error); status = "Scriptlet 注册失败：" + failure;
            // Partial registration must not keep executing after reporting a failure.
            // Never close the shared tab DevTools connection from a child OOPIF session.
            return removeRegistrations().handle((value, cleanupError) -> {
                if (cleanupError != null && !detached && session.isEmpty() && !isAlreadyRemovedError(cleanupError)) {
                    cdp.close("Scriptlet 清理失败：" + AdBlockService.message(cleanupError));
                }
                return (Void) null;
            });
        }, loop).thenCompose(future -> future).thenRunAsync(() -> {
            busy = false;
            CompletableFuture<Void> pendingQueued = queuedFuture;
            String nextUrl = queuedUrl;
            queuedUrl = null;
            queuedFuture = null;
            if (stopped) {
                if (pendingQueued != null) pendingQueued.complete(null);
                return;
            }
            ready = failure.isEmpty() && selected == engine.get() && settings == config.get();
            if (ready && (!reused[0] || documents == 0)) {
                status = registrations.isEmpty() ? "没有适用的 Scriptlet 规则" : "已预注册 · 等待新文档执行";
            }
            if (onRefreshed != null && (!reused[0] || priorEngine != selected || priorConfig != settings)) {
                onRefreshed.run();
            }
            if (nextUrl != null && (!RemoteUrls.site(nextUrl).equals(activeHost) || previousEngine != engine.get() || previousConfig != config.get())) {
                CompletableFuture<Void> followUp = refreshForUrl(nextUrl);
                if (pendingQueued != null) followUp.whenComplete((ignored, err) -> pendingQueued.complete(null));
            } else if (pendingQueued != null) {
                pendingQueued.complete(null);
            }
        }, loop);
        return operation;
    }
    private String registeredHost = "";

    private CompletableFuture<Void> installFrameScript(String name, String source,
                                                       AdBlockEngine selected, JSONObject settings, String generation) {
        return cdp.commandAsync(session, "Page.addScriptToEvaluateOnNewDocument", json("source", source), 3000, false)
                .thenComposeAsync(reply -> {
                    String id = reply.optString("identifier");
                    if (id.isEmpty() || detached) return CompletableFuture.completedFuture(null);
                    if (stopped || !generation.equals(key) || selected != engine.get() || settings != config.get())
                        return cdp.commandAsync(session, "Page.removeScriptToEvaluateOnNewDocument",
                                json("identifier", id), 3000, false).thenApply(v -> (Void) null);
                    registrations.add(id);
                    activeSpecs.put(name, new NativeDevToolsBridge.ScriptSpec(name, source, ""));
                    if (onRefreshed != null) onRefreshed.run();
                    return CompletableFuture.completedFuture(null);
                }, loop);
    }

    // Copied sources already contain the parent's generation marker and site exclusions.
    private boolean sharesGeneration(AdBlockScriptlets parent) {
        return !stopped && !busy && ready && key != null && key.equals(parent.key)
                && !parent.stopped && !parent.busy && parent.ready
                && previousEngine == parent.previousEngine && previousEngine == engine.get()
                && previousConfig == parent.previousConfig && previousConfig == config.get();
    }

    CompletableFuture<Void> prepareFrameFrom(AdBlockScriptlets parent, String url, String host) {
        if (stopped) return CompletableFuture.completedFuture(null);
        if (busy) return operation.thenComposeAsync(v -> prepareFrameFrom(parent, url, host), loop);
        if (previousEngine != engine.get() || previousConfig != config.get()) {
            return refreshForUrl(url);
        }
        return sharesGeneration(parent) && parent.activeSpecs.containsKey("adblock:frame:" + normalizeHost(host))
                ? syncMissingFramesFrom(parent) : prepareFrame(url);
    }

    CompletableFuture<Void> syncMissingFramesFrom(AdBlockScriptlets parent) {
        if (!sharesGeneration(parent)) return CompletableFuture.completedFuture(null);
        AdBlockEngine selected = engine.get();
        JSONObject settings = config.get();
        String generation = key;
        if (selected == null || settings == null || !settings.optBoolean("enabled"))
            return CompletableFuture.completedFuture(null);
        Map<String, NativeDevToolsBridge.ScriptSpec> parentFrames = parent.frameSpecsSnapshot();
        if (parentFrames.isEmpty()) return CompletableFuture.completedFuture(null);
        List<CompletableFuture<?>> pendingFutures = new ArrayList<>();
        for (String name : parentFrames.keySet()) {
            CompletableFuture<Void> existing = framePrograms.get(normalizeHost(name.substring("adblock:frame:".length())));
            if (existing != null) pendingFutures.add(existing);
        }
        Map<String, NativeDevToolsBridge.ScriptSpec> missing = selectMissingFrameSpecs(
                parentFrames, matchesHost(activeHost), activeHost, framePrograms.keySet(), 64);
        for (Map.Entry<String, NativeDevToolsBridge.ScriptSpec> entry : missing.entrySet()) {
            String name = entry.getKey();
            String host = normalizeHost(name.substring("adblock:frame:".length()));
            CompletableFuture<Void> added = installFrameScript(name, entry.getValue().source, selected, settings, generation);
            framePrograms.put(host, added);
            added.whenCompleteAsync((v, error) -> {
                if (error != null || !activeSpecs.containsKey(name)) framePrograms.remove(host, added);
            }, loop);
            pendingFutures.add(added);
        }
        return pendingFutures.isEmpty()
                ? CompletableFuture.completedFuture(null)
                : CompletableFuture.allOf(pendingFutures.toArray(new CompletableFuture<?>[0]));
    }

    CompletableFuture<Void> prepareFrame(String url) {
        String host = normalizeHost(RemoteUrls.site(url));
        if (stopped || host.isEmpty()) return CompletableFuture.completedFuture(null);
        if (busy) return operation.thenComposeAsync(v -> prepareFrame(url), loop);
        if (matchesHost(host)) return CompletableFuture.completedFuture(null);
        CompletableFuture<Void> existing = framePrograms.get(host);
        if (existing != null) return existing;
        AdBlockEngine selected = engine.get();
        JSONObject settings = config.get();
        String generation = key;
        if (generation == null) {
            return selected != null && settings != null && settings.optBoolean("enabled")
                    ? refreshForUrl(url) : CompletableFuture.completedFuture(null);
        }
        if (selected == null || settings == null || !settings.optBoolean("enabled")
                || framePrograms.size() >= 64) return CompletableFuture.completedFuture(null);
        CompletableFuture<Void> added = selected.scriptletsForUrl(url).thenComposeAsync(programs -> {
            String program = programs.optString("MAIN");
            if (program.isEmpty() || stopped || !generation.equals(key) || selected != engine.get() || settings != config.get())
                return CompletableFuture.completedFuture(null);
            String source = wrap(program, settings, host);
            String name = "adblock:frame:" + host;
            return installFrameScript(name, source, selected, settings, generation);
        }, loop);
        framePrograms.put(host, added);
        added.whenCompleteAsync((v, error) -> {
            if (error != null || !activeSpecs.containsKey("adblock:frame:" + host)) framePrograms.remove(host, added);
        }, loop);
        return added;
    }

    record Popup(String origin, String source, AdBlockEngine engine, JSONObject config) {
        String forTarget(String url, AdBlockEngine selected, JSONObject settings) {
            return engine == selected && config == settings && settings != null && settings.optBoolean("enabled")
                    && RemoteUrls.sameOrigin(origin, url) && AdBlockService.siteEnabled(settings, RemoteUrls.site(url))
                    ? source : null;
        }
    }

    // Only reuse a confirmed MAIN registration for the opener's own origin.
    Popup popup(String url) {
        String host = RemoteUrls.site(url);
        if (stopped || !session.isEmpty() || host.isEmpty() || !matchesHost(host)
                || registeredMain.isEmpty() || !host.equals(registeredHost) || previousConfig == null
                || !previousConfig.optBoolean("enabled") || !AdBlockService.siteEnabled(previousConfig, host)) return null;
        java.net.URI address = RemoteUrls.webUri(url);
        String origin = address.getScheme() + "://" + address.getRawAuthority();
        String script = wrap(registeredMain, previousConfig, host, origin);
        // The frame API runs in an isolated world. Insert only the MAIN program
        // into the inherited blank document and remove its element synchronously.
        String source = """
                (() => {
                  try {
                    if (location.href !== 'about:blank' || !opener || self !== top
                        || self.origin !== __ORIGIN__ || opener.location.origin !== self.origin) return;
                    const script = document.createElement('script');
                    script.textContent = __SCRIPT__;
                    try { document.documentElement.appendChild(script); }
                    finally { script.remove(); }
                  } catch (_) { /* The initial document may already be gone. */ }
                })();
                """.replace("__ORIGIN__", ScriptSource.asciiJson(JSONObject.quote(origin)))
                   .replace("__SCRIPT__", JSONObject.quote(script));
        return new Popup(origin, source, previousEngine, previousConfig);
    }

    private String wrap(String source, JSONObject settings, String host) {
        return wrap(source, settings, host, null);
    }

    private String wrap(String source, JSONObject settings, String host, String popupOrigin) {
        JSONArray sites = settings.optJSONArray("disabledSites");
        JSONObject options = json("key", key, "host", host, "enabled", settings.optBoolean("enabled"),
                "disabledSites", sites == null ? new JSONArray() : sites);
        if (popupOrigin != null) put(options, "popupOrigin", popupOrigin);
        // Insert the program last so placeholder-like subscription arguments remain literal data.
        return ScriptSource.requireAscii(bootstrap.replace("__CONFIG__", ScriptSource.asciiJson(options.toString()))
                .replace("__PROGRAM__", ScriptSource.asciiJson(source)));
    }
    void event(String method, JSONObject params) {
        if (stopped) return;
        if (method.equals("Runtime.executionContextCreated")) {
            JSONObject context = params.optJSONObject("context"), aux = context == null ? null : context.optJSONObject("auxData");
            if (aux == null || !(aux.optBoolean("isDefault") || world.equals(context.optString("name")))) return;
            String unique = context.optString("uniqueId");
            if (!unique.isEmpty() && contexts.size() < 256) contexts.put(unique, context.optInt("id"));
        } else if (method.equals("Runtime.executionContextsCleared")) {
            contexts.clear(); inspected.clear(); inspecting.clear(); attempts.clear();
        } else if (method.equals("Runtime.executionContextDestroyed")) {
            String unique = params.optString("executionContextUniqueId"); int id = params.optInt("executionContextId", -1);
            contexts.entrySet().removeIf(entry -> !unique.isEmpty() ? entry.getKey().equals(unique) : entry.getValue() == id);
            inspected.retainAll(contexts.keySet()); inspecting.retainAll(contexts.keySet()); attempts.keySet().retainAll(contexts.keySet());
        }
    }
    private CompletableFuture<Void> removeRegistrations() {
        return removeAll(registrations, id -> cdp.commandAsync(session, "Page.removeScriptToEvaluateOnNewDocument",
                json("identifier", id), 3000, false), loop);
    }
    static boolean isAlreadyRemovedError(Throwable error) {
        return CdpErrors.isAlreadyRemoved(error);
    }
    static CompletableFuture<Void> removeAll(List<String> registrations,
            java.util.function.Function<String, CompletableFuture<?>> remove, Executor loop) {
        List<CompletableFuture<?>> pending = new ArrayList<>();
        for (String id : new ArrayList<>(registrations)) {
            try {
                pending.add(remove.apply(id).handleAsync((ignored, err) -> {
                    if (err == null || isAlreadyRemovedError(err)) {
                        registrations.remove(id);
                        return null;
                    }
                    throw err instanceof CompletionException ce ? ce : new CompletionException(err);
                }, loop));
            } catch (RuntimeException failure) {
                if (isAlreadyRemovedError(failure)) {
                    registrations.remove(id);
                } else {
                    CompletableFuture<Void> rejected = new CompletableFuture<>();
                    rejected.completeExceptionally(failure); pending.add(rejected);
                }
            }
        }
        return CompletableFuture.allOf(pending.toArray(new CompletableFuture<?>[0]));
    }
    CompletableFuture<Void> close() {
        stopped = true; ready = false; hasRegisteredPrograms = false;
        registeredMain = ""; registeredIsolated = ""; registeredConfigKey = "";
        queuedUrl = null;
        if (queuedFuture != null) { queuedFuture.complete(null); queuedFuture = null; }
        contexts.clear(); inspected.clear(); attempts.clear();
        return operation.handle((value, error) -> null).thenComposeAsync(ignored -> removeRegistrations(), loop);
    }
    void detached() {
        detached = stopped = true; ready = false; hasRegisteredPrograms = false;
        registeredMain = ""; registeredIsolated = ""; registeredConfigKey = "";
        queuedUrl = null;
        if (queuedFuture != null) { queuedFuture.complete(null); queuedFuture = null; }
        registrations.clear(); contexts.clear(); inspected.clear(); inspecting.clear(); attempts.clear();
    }
    private static JSONObject json(Object... pairs) {
        JSONObject out = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) put(out, (String) pairs[i], pairs[i + 1]);
        return out;
    }
    private static void put(JSONObject target, String key, Object value) {
        try { target.put(key, value); } catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }
}
