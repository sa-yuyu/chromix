// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.BuildConfig;
import io.github.chromix.core.ScriptSource;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.script.ScriptEarlyRuntime.Connection;
import io.github.chromix.script.ScriptEarlyRuntime.Prepared;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Builds registration sources outside the connection lock. Only the preparation worker publishes a load. */
final class ScriptPreparation {
    record PrepareResult(String message, Throwable failure, boolean retryable,
            long retryAtMs, int attempts, boolean reportFailure) {}
    record FallbackPayload(String source, String arguments) {}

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
        if (previous == null || !previous.entry.sameContent(entry) || !policy.equals(previous.policy)) return false;
        if (previous.valuesSignature != null) return previous.valuesSignature.equals(Prepared.digest(values));
        return Objects.equals(values, previous.values);
    }

    ScriptRegistrationPlan prepareScripts(long configRevision, Map<String, Prepared> existingById,
            ScriptPreparationState deferred) {
        var selected = ScriptRegistrationPlan.select(store.allowed("global") ? store.all() : List.of());
        List<Prepared> toInstall = new ArrayList<>();
        Set<String> failedIds = new HashSet<>();
        deferred.deferScripts(selected.keySet(), failedIds);
        PrepareResult lastFailure = null;
        for (ScriptStore.Entry entry : selected.values()) {
            if (connection.disposed || configRevision != store.scriptConfigurationRevision()) break;
            try {
                ScriptExclusions exclusions = store.exclusions(entry.id);
                JSONObject policy = new JSONObject()
                        .put("excludeMatch", new JSONArray(exclusions.rules))
                        .put("disabledSites", new JSONArray(store.disabledSites(entry.id)));
                String policyText = policy.toString();
                var snapshot = store.registrationValues(entry);
                Prepared previous = existingById.get(entry.id);
                boolean reuse = unchanged(previous, entry, policyText, snapshot.base());
                if (reuse && Objects.equals(previous.changes, snapshot.changes())) continue;
                Prepared item = reuse ? new Prepared(entry, previous.realm, previous) : new Prepared(entry);
                item.policy = policyText;
                item.recordValues(snapshot.base());
                item.valuesRevision = snapshot.revision();
                item.changes = snapshot.changes();
                item.hasBase = item.values != null;
                if (reuse) {
                    item.baseSource = previous.baseSource;
                    item.hasBase = previous.hasBase;
                    item.source = launch(item);
                    toInstall.add(item);
                    continue;
                }
                ScriptNetwork.Cancellation cancellation = new ScriptNetwork.Cancellation(); loading = cancellation;
                if (connection.disposed) { cancellation.abort(); break; }
                String prefix = startup.get(entry);
                JSONObject config;
                if (prefix == null) {
                    ScriptEngine.ConfigResult loaded = engine.loadConfiguration(entry, cancellation);
                    if (loaded.failure() != null) {
                        failedIds.add(entry.id);
                        lastFailure = mergeFailure(lastFailure, new PrepareResult(
                                "早期脚本准备失败：" + loaded.config().optString("error", loaded.failure().getMessage()),
                                loaded.failure(), loaded.retryable(), loaded.retryAtMs(),
                                loaded.attempts(), loaded.reportFailure()));
                        continue;
                    }
                    prefix = ScriptStartupCache.compile(loaded.config());
                    if (!connection.disposed && configRevision == store.scriptConfigurationRevision()) {
                        startup.put(entry, prefix);
                    }
                }
                config = new JSONObject();
                attachPolicyAndRegex(entry, config, exclusions, policy.getJSONArray("disabledSites"));
                config.put("isIncognito", connection.incognito);
                String boot = source(item, config, prefix, false, true);
                if (item.values == null) {
                    item.source = boot;
                } else {
                    item.baseSource = "let " + item.key + "=" + boot + ";";
                    item.source = launch(item);
                }
                if (connection.disposed || configRevision != store.scriptConfigurationRevision()) break;
                toInstall.add(item);
            } catch (Exception error) {
                failedIds.add(entry.id);
                lastFailure = mergeFailure(lastFailure, new PrepareResult(
                        "早期脚本准备失败：" + error.getMessage(),
                        error, ScriptDependencies.isRetryable(error), 0L, 0, !connection.disposed));
            } finally {
                loading = null;
            }
        }
        return new ScriptRegistrationPlan(selected.keySet(), failedIds, toInstall, lastFailure);
    }

    static PrepareResult mergeFailure(PrepareResult current, PrepareResult next) {
        if (current == null) return next;
        boolean retryable = current.retryable() || next.retryable();
        long retryAtMs;
        if (current.retryable() && next.retryable()) {
            if (current.retryAtMs() > 0 && next.retryAtMs() > 0) {
                retryAtMs = Math.min(current.retryAtMs(), next.retryAtMs());
            } else {
                retryAtMs = Math.max(current.retryAtMs(), next.retryAtMs());
            }
        } else {
            retryAtMs = next.retryable() ? next.retryAtMs() : current.retryAtMs();
        }
        int attempts = Math.max(current.attempts(), next.attempts());
        boolean reportFailure = current.reportFailure() || next.reportFailure();
        PrepareResult primary = next.reportFailure() || !current.reportFailure() ? next : current;
        return new PrepareResult(primary.message(), primary.failure(), retryable, retryAtMs, attempts, reportFailure);
    }

    /** Returns registration parts, rebuilding transiently if sources were already released after root registration. */
    List<Prepared.Part> parts(Prepared item) throws Exception {
        return parts(item, true);
    }

    List<Prepared.Part> parts(Prepared item, boolean needBase) throws Exception {
        if (item.hasBase && !needBase) {
            return List.of(new Prepared.Part(item.announce, item.source != null ? item.source : launch(item)));
        }
        if (item.source != null && (!item.hasBase || item.baseSource != null)) {
            return item.parts();
        }
        String launch = item.hasBase ? (item.source != null ? item.source : launch(item)) : null;
        if (item.hasBase && item.baseSource != null) {
            return List.of(new Prepared.Part(item.key, item.baseSource), new Prepared.Part(item.announce, launch));
        }
        String prefix = loadPrefix(item.entry, new ScriptNetwork.Cancellation());
        JSONObject config = dynamicConfig(item);
        String boot = buildSource(item, config, prefix, false, true, item.hasValues,
                item.hasValues ? store.registrationValues(item.entry).base() : null);
        if (item.hasBase) {
            return List.of(new Prepared.Part(item.key, "let " + item.key + "=" + boot + ";"),
                    new Prepared.Part(item.announce, launch));
        }
        return List.of(new Prepared.Part(item.announce, boot));
    }

    /** Returns only the base initializer part if missing on a target, rebuilding transiently. */
    Prepared.Part basePart(Prepared item) throws Exception {
        if (item.baseSource != null) return new Prepared.Part(item.key, item.baseSource);
        String prefix = loadPrefix(item.entry, new ScriptNetwork.Cancellation());
        JSONObject config = dynamicConfig(item);
        String baseValues = item.hasValues ? store.registrationValues(item.entry).base() : null;
        String boot = buildSource(item, config, prefix, false, true, item.hasValues, baseValues);
        return new Prepared.Part(item.key, "let " + item.key + "=" + boot + ";");
    }

    /** Builds the autoWorld isolated-realm fallback source lazily, only when the page world actually fails. */
    FallbackPayload fallback(Prepared item) throws Exception {
        String prefix = loadPrefix(item.entry, new ScriptNetwork.Cancellation());
        JSONObject config = dynamicConfig(item);
        String values = null;
        String changes = null;
        if (item.entry.script.usesValues) {
            var snapshot = store.registrationValues(item.entry);
            values = snapshot.base();
            changes = snapshot.changes();
        }
        String code = buildSource(item, config, prefix, true, true, values != null, values);
        String args = item.entry.script.usesValues
                ? Prepared.arguments(item.fallbackAnnounce, changes)
                : "";
        return new FallbackPayload(code, args);
    }

    private static final int SHARED_DYNAMIC_THRESHOLD = 4096;

    /** Builds chunked native inheritance specs so large immutable blobs are shared across tabs in C++. */
    List<NativeDevToolsBridge.ScriptSpec> nativeSpecs(Prepared item, String world) throws Exception {
        ScriptStartupCache.CompiledPrefix prefix = loadCompiledPrefix(item.entry, new ScriptNetwork.Cancellation());
        JSONObject config = dynamicConfig(item);
        String baseValues = item.hasValues ? store.registrationValues(item.entry).base() : null;
        List<NativeDevToolsBridge.ScriptSpec.Chunk> chunks = buildChunks(
                connection.templates(), item, config, prefix, false, true, item.hasBase, baseValues,
                item.hasBase ? "let " + item.key + "=" : "",
                item.hasBase ? ";" : "",
                ScriptBrowser.openedWithOpener(connection.contents.get()),
                connection.pagePrimKey, connection.pageStageSecret, connection.wakeBinding, platform);
        if (item.hasBase) {
            String launchCode = item.source != null ? item.source : launch(item);
            return List.of(
                    new NativeDevToolsBridge.ScriptSpec(item.key, chunks, world),
                    new NativeDevToolsBridge.ScriptSpec(item.announce, launchCode, world));
        }
        return List.of(new NativeDevToolsBridge.ScriptSpec(item.announce, chunks, world));
    }

    private String loadPrefix(ScriptStore.Entry entry, ScriptNetwork.Cancellation cancellation) throws Exception {
        return loadCompiledPrefix(entry, cancellation).text();
    }

    ScriptStartupCache.CompiledPrefix loadCompiledPrefix(
            ScriptStore.Entry entry, ScriptNetwork.Cancellation cancellation) throws Exception {
        ScriptStartupCache.CompiledPrefix cached = startup.getCompiled(entry);
        if (cached != null) return cached;
        ScriptEngine.ConfigResult loaded = engine.loadConfiguration(entry, cancellation);
        if (loaded.failure() != null) throw new IllegalStateException(
                loaded.config().optString("error", loaded.failure().getMessage()), loaded.failure());
        String prefix = ScriptStartupCache.compile(loaded.config());
        return startup.putCompiled(entry, prefix);
    }

    private JSONObject dynamicConfig(Prepared item) throws Exception {
        JSONObject config = new JSONObject();
        ScriptExclusions exclusions;
        JSONArray disabledSites;
        if (item.policy == null) {
            exclusions = store.exclusions(item.entry.id);
            disabledSites = new JSONArray(store.disabledSites(item.entry.id));
        } else {
            JSONObject policy = new JSONObject(item.policy);
            JSONArray excludeMatch = policy.optJSONArray("excludeMatch");
            disabledSites = policy.optJSONArray("disabledSites");
            List<String> excludeRules = new ArrayList<>();
            if (excludeMatch != null) {
                for (int i = 0; i < excludeMatch.length(); i++) excludeRules.add(excludeMatch.getString(i));
            }
            exclusions = excludeRules.isEmpty() ? new ScriptExclusions(List.of()) : new ScriptExclusions(excludeRules);
        }
        attachPolicyAndRegex(item.entry, config, exclusions, disabledSites == null ? new JSONArray() : disabledSites);
        config.put("isIncognito", connection.incognito);
        return config;
    }

    // Blink runs registrations in numeric order in the same named world. Keep the
    // initializer in a random lexical binding (never on window) and consume it once.
    // During a replacement either launch can run first, but only one can start it.
    static String launch(Prepared item) {
        String key = item.key;
        return "if(typeof " + key + "==='function'){const run=" + key + ";" + key + "=null;run"
                + item.arguments(false) + ";}";
    }

    static void attachPolicyAndRegex(ScriptStore.Entry entry, JSONObject config,
            ScriptExclusions exclusions, JSONArray disabledSites) throws Exception {
        config.put("excludeMatch", new JSONArray(exclusions.rules))
                .put("disabledSites", disabledSites);
        if (entry.script.usesTld || exclusions.usesTld()) config.put("publicSuffixes", ScriptDomains.matchRules());
        Map<String, int[][]> patterns = entry.script.regexPrograms();
        patterns.putAll(exclusions.regexPrograms());
        config.put("regexPrograms", new JSONObject(patterns));
        Set<String> jsRules = entry.script.jsRegexRules();
        jsRules.addAll(exclusions.jsRegexRules());
        if (!jsRules.isEmpty()) {
            JSONObject jsMap = new JSONObject();
            for (String rule : jsRules) jsMap.put(rule, true);
            config.put("jsRegexRules", jsMap);
        }
    }

    String source(Prepared item, JSONObject original, String prefix, boolean fallback, boolean earlyMode) throws Exception {
        boolean staged = earlyMode && item.values != null;
        return buildSource(item, original, prefix, fallback, earlyMode, staged, item.values);
    }

    private String buildSource(Prepared item, JSONObject original, String prefix,
            boolean fallback, boolean earlyMode, boolean staged, String valuesText) throws Exception {
        return buildSource(connection.templates(), item, original, prefix, fallback, earlyMode, staged, valuesText,
                ScriptBrowser.openedWithOpener(connection.contents.get()),
                connection.pagePrimKey, connection.pageStageSecret, connection.wakeBinding, platform);
    }

    static String buildSource(ScriptTemplates templates, Prepared item, JSONObject original, String prefix,
            boolean fallback, boolean earlyMode, boolean staged, String valuesText,
            boolean openedWithOpener, String pagePrimKey, String pageStageSecret,
            String wakeBinding, JSONObject platform) throws Exception {
        List<NativeDevToolsBridge.ScriptSpec.Chunk> chunks = buildChunks(
                templates, item, original,
                prefix == null ? null : new ScriptStartupCache.CompiledPrefix(prefix, null),
                fallback, earlyMode, staged, valuesText, "", "",
                openedWithOpener, pagePrimKey, pageStageSecret, wakeBinding, platform);
        int total = 0;
        for (var c : chunks) total += c.content.length();
        StringBuilder out = new StringBuilder(total);
        for (var c : chunks) out.append(c.content);
        return out.toString();
    }

    static List<NativeDevToolsBridge.ScriptSpec.Chunk> buildChunks(
            ScriptTemplates templates, Prepared item, JSONObject original,
            ScriptStartupCache.CompiledPrefix compiledPrefix,
            boolean fallback, boolean earlyMode, boolean staged, String valuesText,
            String outerBefore, String outerAfter,
            boolean openedWithOpener, String pagePrimKey, String pageStageSecret,
            String wakeBinding, JSONObject platform) throws Exception {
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
        String realm = fallback ? "content" : item.realm;
        String bootstrap = templates.bootstrap();
        String pageWorld = String.valueOf(realm.equals("page"));
        String earlyModeText = String.valueOf(!fallback && earlyMode);
        String plainPopup = String.valueOf(item.entry.script.plainPopup());
        String openedWithOpenerText = String.valueOf(openedWithOpener);
        String pagePrimKeyJson = JSONObject.quote(pagePrimKey);
        String pageStageSecretJson = JSONObject.quote(pageStageSecret);
        String announce = staged ? "announcement" : JSONObject.quote(fallback ? item.fallbackAnnounce : item.announce);
        String wakeBindingJson = JSONObject.quote(wakeBinding);
        String urlPattern = templates.urlPattern();
        String runtimeConfig = JSONObject.quote(item.key) + "," + JSONObject.quote(item.token)
                + ",[config]," + JSONObject.quote(BuildConfig.VERSION_NAME) + "," + ScriptSource.asciiJson(platform.toString())
                + ",{realm:" + JSONObject.quote(realm) + ",private:true,early:" + earlyModeText
                + ",compileSync:true,waitForDom:true,deferInstall:true,wake:notifyNative}";

        List<NativeDevToolsBridge.ScriptSpec.Chunk> chunks = new ArrayList<>(8);
        StringBuilder current = new StringBuilder(bootstrap.length() + urlPattern.length() + 128);
        if (!outerBefore.isEmpty()) current.append(outerBefore);
        if (staged) current.append("((announcement,edits)=>{");

        Runnable flushInline = () -> {
            if (current.length() > 0) {
                chunks.add(NativeDevToolsBridge.ScriptSpec.Chunk.inline(ScriptSource.requireAscii(current.toString())));
                current.setLength(0);
            }
        };

        int pos = 0;
        while (pos < bootstrap.length()) {
            int open = bootstrap.indexOf("__", pos);
            if (open < 0) {
                current.append(bootstrap, pos, bootstrap.length());
                break;
            }
            current.append(bootstrap, pos, open);
            int close = bootstrap.indexOf("__", open + 2);
            if (close < 0) {
                current.append(bootstrap, open, bootstrap.length());
                break;
            }
            String token = bootstrap.substring(open, close + 2);
            switch (token) {
                case "__PAGE_WORLD__" -> current.append(pageWorld);
                case "__EARLY_MODE__" -> current.append(earlyModeText);
                case "__PLAIN_POPUP__" -> current.append(plainPopup);
                case "__OPENED_WITH_OPENER__" -> current.append(openedWithOpenerText);
                case "__PAGE_PRIM_KEY__" -> current.append(pagePrimKeyJson);
                case "__PAGE_STAGE_SECRET__" -> current.append(pageStageSecretJson);
                case "__ANNOUNCE__" -> current.append(announce);
                case "__WAKE_BINDING__" -> current.append(wakeBindingJson);
                case "__URL_PATTERN__" -> current.append(urlPattern);
                case "__RUNTIME__" -> {
                    if (realm.equals("page")) {
                        current.append("prim.createRuntime(stageSecret,").append(runtimeConfig).append(')');
                    } else {
                        flushInline.run();
                        chunks.add(NativeDevToolsBridge.ScriptSpec.Chunk.shared(
                                templates.runtimeHeadKey(), ScriptSource.requireAscii(templates.runtimeHead())));
                        if (!templates.runtimeTail().isEmpty() || templates.runtime().contains("__CONFIG__")) {
                            current.append(runtimeConfig).append(templates.runtimeTail());
                        }
                    }
                }
                case "__SCRIPT_CONFIG__" -> {
                    String dyn = config.toString();
                    if (compiledPrefix == null) {
                        ScriptSource.appendQuotedAsciiJson(current, dyn, 0, dyn.length());
                    } else {
                        flushInline.run();
                        chunks.add(NativeDevToolsBridge.ScriptSpec.Chunk.shared(
                                compiledPrefix.blobKey(), ScriptSource.requireAscii(compiledPrefix.text())));
                        StringBuilder dynOut = new StringBuilder(dyn.length() + 16);
                        ScriptSource.appendQuotedAsciiJsonContent(dynOut, dyn, 1, dyn.length());
                        dynOut.append('"');
                        String dynAscii = ScriptSource.requireAscii(dynOut.toString());
                        if (compiledPrefix.blobKey() != null && dynAscii.length() >= SHARED_DYNAMIC_THRESHOLD) {
                            chunks.add(NativeDevToolsBridge.ScriptSpec.Chunk.shared(
                                    ScriptStartupCache.blobKey("dyn", dynAscii), dynAscii));
                        } else {
                            current.append(dynAscii);
                        }
                    }
                    if (valuesText != null) {
                        StringBuilder valOut = new StringBuilder(valuesText.length() + 16);
                        valOut.append(',');
                        ScriptSource.appendQuotedAsciiJson(valOut, valuesText, 0, valuesText.length());
                        String valAscii = ScriptSource.requireAscii(valOut.toString());
                        if (compiledPrefix != null && compiledPrefix.blobKey() != null
                                && valAscii.length() >= SHARED_DYNAMIC_THRESHOLD) {
                            flushInline.run();
                            chunks.add(NativeDevToolsBridge.ScriptSpec.Chunk.shared(
                                    ScriptStartupCache.blobKey("val", valAscii), valAscii));
                        } else {
                            current.append(valAscii);
                        }
                    }
                    if (staged) current.append(",edits");
                }
                default -> {
                    current.append(bootstrap, open, open + 2);
                    pos = open + 2;
                    continue;
                }
            }
            pos = close + 2;
        }
        if (staged) current.append("\n})");
        if (!outerAfter.isEmpty()) current.append(outerAfter);
        flushInline.run();
        return chunks;
    }
}
