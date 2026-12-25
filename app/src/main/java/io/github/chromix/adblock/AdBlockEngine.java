package io.github.chromix.adblock;

import io.github.chromix.core.RemoteUrls;
import android.content.pm.ApplicationInfo;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.io.InputStream;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

final class AdBlockEngine implements AutoCloseable {
    private final JSONArray sourceIds = new JSONArray();
    private final java.util.List<AdBlockListDirectives.SourceMap> sourceMaps = new java.util.ArrayList<>();
    private final java.util.Map<String, String> titles = new java.util.HashMap<>();
    volatile JSONObject status = new JSONObject();
    volatile boolean failed;
    volatile long lastPrepareMs;
    boolean snapshotHit;
    private volatile JSONObject settings;
    private boolean hasCsp;
    private final AdBlockNative worker;
    private final AdBlockListDirectives directives;
    private volatile boolean stopped;
    private final String session = java.util.UUID.randomUUID().toString();
    private final java.util.concurrent.atomic.AtomicInteger timeouts = new java.util.concurrent.atomic.AtomicInteger();

    AdBlockEngine(ApplicationInfo module, AdBlockListDirectives directives) {
        this.directives = directives;
        worker = new AdBlockNative(module);
    }

    void prepare(JSONObject config, JSONArray lists, BiConsumer<Integer, Integer> progress) throws Exception {
        long start = android.os.SystemClock.elapsedRealtime();
        configureSources(config);
        compileLists(lists, progress);
        lastPrepareMs = android.os.SystemClock.elapsedRealtime() - start;
    }

    private void configureSources(JSONObject config) throws Exception {
        configure(config);
        titles.put("user-rules", "自定义规则");
        JSONArray subscriptions = config.optJSONArray("subscriptions");
        for (int i = 0; subscriptions != null && i < subscriptions.length(); i++) {
            JSONObject source = subscriptions.getJSONObject(i);
            titles.put(source.getString("url"), source.optString("title"));
        }
    }

    private void compileLists(JSONArray lists, BiConsumer<Integer, Integer> progress) throws Exception {
        // Page block records need the matched rule and its source even when request logging is off.
        worker.start(true).get(10, TimeUnit.SECONDS);
        for (int i = 0; i < lists.length(); i++) {
            if (progress != null) progress.accept(i + 1, lists.length());
            JSONObject list = lists.getJSONObject(i);
            var positions = new AdBlockListDirectives.SourceMap();
            String text = directives.expanded(list, positions);
            sourceMaps.add(positions);
            sourceIds.put(list.getString("id"));
            worker.addList(text.getBytes(StandardCharsets.UTF_8),
                    list.optBoolean("trusted")).get(60, TimeUnit.SECONDS);
        }
        if (progress != null) progress.accept(lists.length() + 1, lists.length());
        int[] counts = worker.finishBuild().get(90, TimeUnit.SECONDS);
        hasCsp = counts[2 * lists.length()] != 0;
        JSONObject sources = new JSONObject();
        int total = 0, cosmetic = 0;
        for (int i = 0; i < lists.length(); i++) {
            sources.put(lists.getJSONObject(i).getString("id"), counts[2 * i] + counts[2 * i + 1]);
            total += counts[2 * i];
            cosmetic += counts[2 * i + 1];
        }
        status = new JSONObject().put("ready", true).put("networkRules", total).put("cosmeticRules", cosmetic).put("sourceCounts", sources);
    }

    void restore(java.io.File file, String key, JSONObject config) throws Exception {
        long start = android.os.SystemClock.elapsedRealtime();
        configureSources(config);
        JSONObject meta = new JSONObject(worker.restoreSnapshot(file, key).get(60, TimeUnit.SECONDS));
        JSONArray sources = meta.getJSONArray("ids"), maps = meta.getJSONArray("maps");
        if (maps.length() != sources.length()) throw new java.io.IOException("Invalid snapshot source count");
        for (int i = 0; i < sources.length(); i++) {
            sourceIds.put(sources.getString(i));
            sourceMaps.add(AdBlockListDirectives.SourceMap.restore(maps.getJSONArray(i)));
        }
        status = meta.getJSONObject("status");
        hasCsp = meta.getBoolean("hasCsp");
        lastPrepareMs = android.os.SystemClock.elapsedRealtime() - start;
        snapshotHit = true;
    }

    void saveSnapshot(java.io.File file, String key) throws Exception {
        JSONArray maps = new JSONArray();
        for (var map : sourceMaps) maps.put(map.snapshot());
        JSONObject meta = new JSONObject().put("ids", sourceIds).put("maps", maps)
                .put("status", status).put("hasCsp", hasCsp);
        java.io.File temp = java.io.File.createTempFile("adblock-", ".tmp", file.getParentFile());
        CompletableFuture<Void> write = null;
        try {
            write = worker.writeSnapshot(temp, key, meta.toString());
            write.get(60, TimeUnit.SECONDS);
            java.nio.file.Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            // A timed-out JNI call can still be serializing before it opens the file.
            if (write != null && !write.isDone()) write.whenComplete((ignored, failure) -> temp.delete());
            else java.nio.file.Files.deleteIfExists(temp.toPath());
        }
    }

    CompletableFuture<AdBlockDecision> match(JSONObject details, boolean explain) {
        String host = RemoteUrls.site(details.optString("topURL"));
        JSONArray sites = settings.optJSONArray("disabledSites");
        for (int i = 0; sites != null && i < sites.length(); i++)
            if (sites.optString(i).equalsIgnoreCase(host)) return CompletableFuture.completedFuture(AdBlockDecision.ALLOW_SITE_EXCEPTION);
        return worker.decision(details.optString("url"), details.optString("originURL"),
                details.optString("type"), details.optString("method", "GET")).thenApply(value -> {
            timeouts.set(0);
            if (value == null) return AdBlockDecision.ALLOW_NO_MATCH;
            if ((explain || "block".equals(value.optString("action"))) && value.has("sourceIndex")) {
                int index = value.optInt("sourceIndex", -1);
                if (index >= 0 && index < sourceMaps.size() && index < sourceIds.length()) {
                    String source = sourceIds.optString(index);
                    var location = sourceMaps.get(index).locate(value.optInt("sourceLine"));
                    JSONObject origin = AdBlockCosmetics.object("source", source, "title", titles.get(source),
                            "resource", location.resource(), "line", location.line());
                    try { value.put("origins", new JSONArray().put(origin)); }
                    catch (org.json.JSONException e) { throw new IllegalStateException(e); }
                }
            }
            return AdBlockDecision.from(value);
        });
    }

    boolean hasResponseModifiers() { return hasCsp; }
    void configure(JSONObject config) { settings = config; }
    CompletableFuture<JSONObject> scriptletsForUrl(String url) {
        if (RemoteUrls.webUri(url) == null) return CompletableFuture.completedFuture(new JSONObject());
        return worker.scripts(url);
    }
    CompletableFuture<JSONObject> appendRule(String rules, String url, String selector) {
        String host = RemoteUrls.site(url);
        if (host.isEmpty() || selector == null || selector.trim().isEmpty() || selector.length() > 4096
                || selector.indexOf('\n') >= 0 || selector.indexOf('\r') >= 0 || selector.indexOf(0) >= 0)
            throw new IllegalArgumentException("元素选择器无效");
        return worker.validatedRule(host + "##" + selector.trim()).thenApply(rule -> {
            boolean exists = java.util.Arrays.stream(rules.split("\\n")).anyMatch(line -> line.trim().equals(rule));
            String updated = exists ? rules : rules + (rules.isEmpty() || rules.endsWith("\n") ? "" : "\n") + rule + "\n";
            if (updated.getBytes(StandardCharsets.UTF_8).length > 1024 * 1024) throw new IllegalArgumentException("自定义规则超过 1 MiB");
            return AdBlockCosmetics.object("customRules", updated, "rule", rule, "added", !exists);
        });
    }

    CompletableFuture<JSONObject> cosmetic(JSONObject details) {
        String url = details.optString("url").split("#", 2)[0];
        JSONArray classes = details.optJSONArray("classes");
        JSONArray ids = details.optJSONArray("ids");
        JSONArray survey = new JSONArray().put(classes == null ? new JSONArray() : classes)
                .put(ids == null ? new JSONArray() : ids);
        return worker.cosmetic(url, survey.toString()).thenApply(plan -> AdBlockCosmetics.object(
                "sessionId", session, "revision", 0, "enabled", true,
                "url", url, "documentId", details.optString("documentId"),
                "css", plan.optJSONArray("css")));
    }
    void recordTimeout() { if (timeouts.incrementAndGet() >= 5) failed = true; }
    boolean isUnavailable() { return stopped || failed; }
    @Override public void close() { stopped = true; worker.close(); }
    private static final String[] CORE_RESOURCES = {
            "page.js",
            "scriptlet-bootstrap.js"
    };
    private static final ConcurrentHashMap<String, String> RESOURCE_CACHE = new ConcurrentHashMap<>();

    static void preloadCoreResources() {
        for (String name : CORE_RESOURCES) {
            try { resource(name); }
            catch (Exception ignored) { }
        }
    }

    static String resource(String name) throws Exception {
        String cached = RESOURCE_CACHE.get(name);
        if (cached != null) return cached;
        try (InputStream input = AdBlockEngine.class.getResourceAsStream("/io/github/chromix/adblock/" + name)) {
            if (input == null) {
                throw new IllegalStateException("缺少广告引擎资源：" + name + "（若刚更新了 chromix，请重启 Chrome 后重试）");
            }
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            byte[] bytes = new byte[16384]; int count;
            while ((count = input.read(bytes)) != -1) output.write(bytes, 0, count);
            String content = output.toString(StandardCharsets.UTF_8.name());
            RESOURCE_CACHE.putIfAbsent(name, content);
            return content;
        }
    }
}
