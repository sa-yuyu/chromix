// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.RemoteUrls;


import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.CdpClient;
import io.github.chromix.core.CdpScriptRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** All mutable protocol state belongs to the page session's queue. No main-world bridge. */
public final class AdBlockCosmetics {
    /** Structured failure raised by picker stylesheet/entry availability checks. */
    public static final class PickerException extends IllegalStateException {
        public enum Reason { STYLE_UNAVAILABLE, ENTRY_NOT_READY, PICKER_ENDED }
        public final Reason reason;

        public PickerException(Reason reason, String message) {
            super(message);
            this.reason = reason;
        }
    }

    interface RuleSaver {
        CompletableFuture<JSONObject> save(String url, String selector, BooleanSupplier active);
    }
    private final CdpClient cdp;
    private final String session;
    private final AdBlockFrames frames;
    private final Supplier<AdBlockEngine> engine;
    private final Supplier<JSONObject> config;
    private final Executor loop;
    private final RuleSaver saver;
    private final String nonce = UUID.randomUUID().toString().replace("-", "");
    private final String world = "ChromeAdblock_" + nonce, binding = "__adblock_" + nonce, key = "__adblockPage_" + nonce;
    private static final int DOCUMENT_LIMIT = 128;
    private final Map<Integer, Document> documents = new LinkedHashMap<>();
    private final Set<String> creating = new HashSet<>();
    private String source, registration;
    private boolean enabled, stopped, detached, forceSheetVerified;
    private CompletableFuture<Void> installation = CompletableFuture.completedFuture(null), cleanup;
    private AdBlockEngine previousEngine;
    private JSONObject previousConfig;
    private long nextHeartbeat;
    private volatile Document picking;
    private volatile java.util.concurrent.atomic.AtomicBoolean pickerPermit;
    private Consumer<JSONObject> pickerListener;
    volatile String status = "元素隐藏尚未连接";

    private static final class Document {
        final int context;
        final String unique, frame, id = UUID.randomUUID().toString();
        String loader, url = "", top = "", sheet, previewSheet;
        boolean booted, scriptReady, saving, suspended, styleUnavailable, heartbeatPending;
        long nextInstall;
        AdBlockEngine planEngine;
        JSONObject planConfig;
        volatile boolean active = true;
        volatile long epoch;
        JSONObject plan;
        final Map<Integer, CompletableFuture<?>> requests = new HashMap<>();
        CompletableFuture<Void> styles = CompletableFuture.completedFuture(null);
        Document(int context, String unique, String frame, String loader) {
            this.context = context; this.unique = unique; this.frame = frame; this.loader = loader;
        }
    }
    AdBlockCosmetics(CdpClient cdp, AdBlockFrames frames, Supplier<AdBlockEngine> engine,
            Supplier<JSONObject> config, Executor loop, RuleSaver saver) {
        this(cdp, frames, engine, config, loop, saver, "");
    }
    AdBlockCosmetics(CdpClient cdp, AdBlockFrames frames, Supplier<AdBlockEngine> engine,
            Supplier<JSONObject> config, Executor loop, RuleSaver saver, String session) {
        this.session = session;
        this.cdp = cdp; this.frames = frames; this.engine = engine; this.config = config; this.loop = loop; this.saver = saver;
    }
    CompletableFuture<Void> installAsync() {
        try {
            source = "(()=>{" + AdBlockEngine.resource("cosmetic-runtime.js") + "\n" + AdBlockEngine.resource("element-picker.js") + "\n" + AdBlockEngine.resource("page.js") + "\ninstall("
                    + JSONObject.quote(binding) + "," + JSONObject.quote(key) + ");})()";
        } catch (Exception error) { return failed(error); }
        CompletableFuture<JSONObject> css = setup("DOM.enable", new JSONObject())
                .thenComposeAsync(v -> setup("CSS.enable", new JSONObject()), loop);
        CompletableFuture<JSONObject> runtime = setup("Runtime.enable", new JSONObject())
                .thenComposeAsync(v -> setup("Runtime.addBinding", object("name", binding, "executionContextName", world)), loop);
        installation = CompletableFuture.allOf(css, runtime)
                .thenComposeAsync(v -> stopped || detached ? AdBlockCosmetics.<JSONObject>failed(new CancellationException())
                        : cdp.scripts(session).addAsync(CdpScriptRegistry.parameters(source, world, false), 8000, false, null), loop)
                .thenAcceptAsync(result -> {
                    if (detached) return;
                    registration = CdpScriptRegistry.identifier(result);
                    if (!stopped) { enabled = true; status = "元素隐藏入口已连接"; tick(); }
                }, loop);
        return installation;
    }
    private CompletableFuture<JSONObject> setup(String method, JSONObject params) {
        return stopped ? failed(new CancellationException()) : command(method, params);
    }
    void unavailable(Exception error) { status = "元素隐藏入口不可用：" + error.getClass().getSimpleName(); }
    private static String normalized(String url) {
        int hash = url.indexOf('#'); return hash < 0 ? url : url.substring(0, hash);
    }
    private boolean supported(String url) {
        return RemoteUrls.webUri(url) != null;
    }
    private boolean current(Document doc) {
        return enabled && !stopped && doc.active && documents.get(doc.context) == doc
                && doc.loader.equals(frames.loader(doc.frame)) && supported(frames.documentUrl(doc.frame))
                && supported(frames.topUrl());
    }
    private boolean allowed(Document doc) {
        JSONObject settings = config.get();
        if (!current(doc) || settings == null || !settings.optBoolean("enabled")) return false;
        JSONArray sites = settings.optJSONArray("disabledSites"); String host = RemoteUrls.site(frames.topUrl());
        if (sites != null) for (int i = 0; i < sites.length(); i++) if (host.equalsIgnoreCase(sites.optString(i))) return false;
        return true;
    }
    private boolean makeRoom(String frame) {
        if (documents.size() < DOCUMENT_LIMIT) return true;
        Document victim = null;
        Set<String> attached = frames.ids();
        for (Document doc : documents.values()) {
            if (doc == picking || doc.saving) continue;
            if (!doc.active || !attached.contains(doc.frame) || !doc.loader.equals(frames.loader(doc.frame))) {
                victim = doc;
                break;
            }
            if (victim == null && !doc.frame.equals(frames.root())
                    && (doc.suspended || frames.documentUrl(doc.frame).isEmpty())) victim = doc;
        }
        if (victim == null && frame.equals(frames.root())) {
            for (Document doc : documents.values()) {
                if (doc != picking && !doc.saving && !doc.frame.equals(frame)) { victim = doc; break; }
            }
        }
        if (victim == null) return false;
        documents.remove(victim.context);
        retire(victim);
        return true;
    }

    void event(String method, JSONObject params) throws Exception {
        if (stopped) return;
        if (method.equals("Runtime.executionContextCreated")) {
            JSONObject context = params.getJSONObject("context"), aux = context.optJSONObject("auxData");
            if (!world.equals(context.optString("name")) || aux == null || aux.optBoolean("isDefault")
                    || !"isolated".equals(aux.optString("type")) || context.optString("uniqueId").isEmpty()) return;
            String frame = aux.optString("frameId");
            Document doc = new Document(context.getInt("id"), context.getString("uniqueId"), frame,
                    frames.documentUrl(frame).isEmpty() ? "" : frames.loader(frame));
            if (!documents.containsKey(doc.context) && !makeRoom(frame)) { status = "元素隐藏文档数量已达上限"; return; }
            Document old = documents.put(doc.context, doc); if (old != null) retire(old);
        } else if (method.equals("Runtime.executionContextDestroyed")) {
            Document doc = documents.get(params.optInt("executionContextId"));
            if (doc != null && (!params.has("executionContextUniqueId") || doc.unique.equals(params.optString("executionContextUniqueId")))) {
                documents.remove(doc.context); retire(doc);
            }
        } else if (method.equals("Runtime.executionContextsCleared")) {
            for (Document doc : new ArrayList<>(documents.values())) retire(doc);
            documents.clear();
        } else if (method.equals("Runtime.bindingCalled") && binding.equals(params.optString("name"))) {
            Document doc = documents.get(params.optInt("executionContextId"));
            String payload = params.optString("payload");
            if (doc == null || payload.length() > 256 * 1024) return;
            JSONObject data = new JSONObject(payload);
            if ("ready".equals(data.optString("type"))) { doc.scriptReady = true; boot(doc); return; }
            if (!doc.id.equals(data.optString("documentId")) || !current(doc)) return;
            receive(doc, data);
        }
        if (method.startsWith("Page.frame") || method.equals("Page.navigatedWithinDocument") || method.equals("Network.requestWillBeSent") || method.equals("Network.loadingFailed")) reconcile();
    }
    private void boot(Document doc) {
        if (!doc.booted && doc.loader.isEmpty() && supported(frames.documentUrl(doc.frame))) doc.loader = frames.loader(doc.frame);
        if (!doc.scriptReady || doc.booted || !current(doc)) return;
        doc.url = normalized(frames.documentUrl(doc.frame)); doc.top = normalized(frames.topUrl()); doc.booted = true;
        evaluate(doc, "start(" + JSONObject.quote(doc.id) + ")", false).whenCompleteAsync((value, error) -> {
            if (error != null && current(doc)) status = "元素隐藏执行器启动失败";
        }, loop);
    }
    String worldName() { return world; }
    boolean hasDocument(int context) { return documents.containsKey(context); }
    String documentLoader(int context) {
        Document doc = documents.get(context);
        return doc == null ? null : doc.loader;
    }

    private void reconcile() {
        for (Document doc : new ArrayList<>(documents.values())) {
            if (!doc.booted && doc.loader.isEmpty() && supported(frames.documentUrl(doc.frame))) doc.loader = frames.loader(doc.frame);
            // A newly-created world can arrive while the frame is navigating with the old loader still recorded.
            boolean loaderMismatch = (!doc.loader.isEmpty() || doc.booted) && !doc.loader.equals(frames.loader(doc.frame));
            if (!frames.ids().contains(doc.frame) || loaderMismatch) {
                documents.remove(doc.context); retire(doc); continue;
            }
            if (!current(doc)) {
                if (!doc.suspended) invalidate(doc);
                doc.suspended = true; continue;
            }
            if (doc.suspended) { doc.suspended = false; doc.url = ""; }
            String url = normalized(frames.documentUrl(doc.frame)), top = normalized(frames.topUrl());
            if (doc.booted && (!url.equals(doc.url) || !top.equals(doc.top))) {
                invalidate(doc); doc.url = url; doc.top = top;
                evaluate(doc, "refresh()", false);
            }
            boot(doc);
            if (!doc.scriptReady && System.nanoTime() >= doc.nextInstall && source != null) {
                doc.nextInstall = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                evaluateSource(doc, source, false);
            }
        }
    }
    void tick() {
        if (!enabled || stopped) return;
        reconcile();
        boolean changed = previousEngine != engine.get() || previousConfig != config.get();
        previousEngine = engine.get(); previousConfig = config.get();
        boolean heartbeat = System.nanoTime() >= nextHeartbeat;
        if (heartbeat) nextHeartbeat = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        for (Document doc : documents.values()) if (current(doc) && doc.booted) {
            if (changed) { invalidate(doc); evaluate(doc, "reset()", false); }
            if (heartbeat && !doc.heartbeatPending) {
                doc.heartbeatPending = true;
                evaluateSource(doc, pageCall("heartbeat()"), true).whenCompleteAsync((value, error) -> {
                    doc.heartbeatPending = false;
                    if (error == null && Boolean.FALSE.equals(value) && current(doc)) status = "页面执行器已停止，请刷新网页";
                }, loop);
            }
        }
        for (String frame : frames.ids()) {
            if (!supported(frames.documentUrl(frame)) || !supported(frames.topUrl()) || creating.contains(frame)) continue;
            boolean known = false;
            for (Document doc : documents.values()) if (frame.equals(doc.frame) && doc.active) { known = true; break; }
            if (known || documents.size() + creating.size() >= DOCUMENT_LIMIT
                    && (!creating.isEmpty() || !makeRoom(frame))) continue;
            creating.add(frame);
            command("Page.createIsolatedWorld", object("frameId", frame, "worldName", world))
                    .whenCompleteAsync((result, error) -> {
                        creating.remove(frame);
                        if (stopped || error != null) { if (error != null) status = "部分 frame 的隔离世界不可用"; return; }
                        Document doc = documents.get(result.optInt("executionContextId"));
                        if (doc != null && current(doc)) evaluateSource(doc, source, false);
                    }, loop);
        }
    }
    private void receive(Document doc, JSONObject data) throws Exception {
        String type = data.optString("type"); int id = data.optInt("id");
        if ("status".equals(type)) {
            JSONObject state = data.optJSONObject("status");
            if (state != null && "error".equals(state.optString("state"))) status = "元素隐藏异常：" + shortMessage(state.optString("message"));
            else if (state != null && "applied".equals(state.optString("state"))) {
                status = "元素隐藏样式已应用";
                if (state.optBoolean("truncatedSurvey")) status += " · 通用规则扫描已达上限";
            } else if (state != null && "disabled".equals(state.optString("state"))) {
                status = "本页元素过滤已暂停";
            }
            return;
        }
        if ("picker".equals(type)) {
            JSONObject state = data.optJSONObject("state");
            if (picking == doc && pickerListener != null && state != null) pickerListener.accept(state);
            return;
        }
        if ("cancel".equals(type)) {
            CompletableFuture<?> request = doc.requests.remove(id); if (request != null) request.cancel(false); return;
        }
        if (id <= 0 || doc.requests.containsKey(id) || doc.requests.size() >= 8) return;
        CompletableFuture<?> response;
        long epoch = doc.epoch;
        AdBlockEngine selected = engine.get(); JSONObject settings = config.get();
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        switch (type) {
            case "query" -> {
                if (!normalized(data.optString("url")).equals(normalized(frames.documentUrl(doc.frame))) || selected == null) {
                    reply(doc, id, null, new IllegalStateException("页面地址已变化")); return;
                }
                JSONArray classes = data.getJSONArray("classes"), ids = data.getJSONArray("ids");
                if (classes.length() + ids.length() > 20000) { reply(doc, id, null, new IllegalArgumentException("页面特征数量超限")); return; }
                JSONObject details = object("url", frames.documentUrl(doc.frame), "topURL", frames.topUrl(),
                        "documentId", doc.id, "classes", classes, "ids", ids);
                CompletableFuture<JSONObject> query = selected.cosmetic(details);
                CompletableFuture<JSONObject> plan = query.thenApplyAsync(result -> {
                    if (!current(doc) || doc.epoch != epoch || selected != engine.get() || settings != config.get()) throw new CancellationException();
                    if (!allowed(doc)) result = object("documentId", doc.id, "url", normalized(frames.documentUrl(doc.frame)),
                            "sessionId", result.optString("sessionId"), "revision", result.optLong("revision"),
                            "enabled", false, "reason", "site-exception", "css", new JSONArray());
                    JSONArray css = result.optJSONArray("css"); int size = 0;
                    if (css == null || css.length() > 256) throw new IllegalArgumentException("外观样式超出范围");
                    for (int i = 0; i < css.length(); i++) size += css.optString(i).length();
                    if (size > 4 * 1024 * 1024) throw new IllegalArgumentException("外观样式超过 4 Mi 字符");
                    doc.planEngine = selected; doc.planConfig = settings;
                    doc.plan = object("ticket", UUID.randomUUID().toString(), "text", cssText(css, result.optBoolean("enabled")));
                    try { result.put("ticket", doc.plan.getString("ticket")); } catch (Exception error) { throw new IllegalStateException(error); }
                    return result;
                }, loop);
                plan.whenComplete((value, error) -> { if (plan.isCancelled()) query.cancel(false); }); response = plan;
            }
            case "apply" -> {
                if (doc.plan == null || doc.planEngine != selected || doc.planConfig != settings || !data.optString("ticket").equals(doc.plan.optString("ticket"))) {
                    reply(doc, id, null, new IllegalStateException("外观规则计划已过期")); return;
                }
                String text = allowed(doc) ? doc.plan.optString("text") : "";
                response = style(doc, false, text, () -> !cancelled.get() && current(doc) && doc.epoch == epoch && selected == engine.get() && settings == config.get()).thenApply(value -> text.isEmpty() ? 0 : 1);
            }
            case "clear" -> response = style(doc, false, "", () -> true);
            case "clearPreview" -> response = style(doc, true, "", () -> true);
            case "preview" -> {
                String selector = data.getString("selector");
                if (picking != doc || !allowed(doc) || selector.trim().isEmpty() || selector.length() > 4096 || selector.matches("(?s).*[{}\\r\\n\\x00].*")) {
                    reply(doc, id, null, new IllegalArgumentException("元素预览无效")); return;
                }
                response = style(doc, true, selector + "\n{display:none!important;}", () -> !cancelled.get() && picking == doc && allowed(doc) && doc.epoch == epoch);
            }
            case "save" -> {
                if (picking != doc || !doc.saving || !allowed(doc)) { reply(doc, id, null, new IllegalStateException("未确认保存元素规则")); return; }
                doc.saving = false;
                java.util.concurrent.atomic.AtomicBoolean permit = pickerPermit;
                response = saver.save(frames.documentUrl(doc.frame), data.getString("selector"),
                        () -> doc.active && doc.epoch == epoch && picking == doc && permit != null && permit.get());
            }
            default -> { reply(doc, id, null, new IllegalArgumentException("未知的页面操作")); return; }
        }
        response.whenComplete((value, error) -> { if (error instanceof CancellationException) cancelled.set(true); });
        doc.requests.put(id, response);
        CompletableFuture<?> operation = response;
        response.whenCompleteAsync((value, error) -> {
            if (doc.requests.remove(id, operation) && doc.active) reply(doc, id, value, error);
        }, loop);
    }
    static String cssText(JSONArray rules, boolean enabled) {
        if (!enabled || rules == null) return "";
        StringBuilder css = new StringBuilder();
        for (int i = 0; i < rules.length(); i++) {
            String entry = rules.optString(i);
            if (!entry.trim().isEmpty()) css.append(entry).append('\n');
        }
        return css.toString();
    }
    private static PickerException pickerCause(Throwable error) {
        int depth = 0;
        for (Throwable cur = error; cur != null && depth++ < 16; cur = cur.getCause()) {
            if (cur instanceof PickerException pe) return pe;
        }
        return null;
    }

    private void reply(Document doc, int id, Object value, Throwable error) {
        String errMsg = null;
        if (error != null) {
            PickerException pe = pickerCause(error);
            errMsg = pe != null ? pe.reason.name() : shortMessage(error.getMessage());
        }
        evaluate(doc, "reply(" + id + "," + jsonValue(value) + ","
                + (errMsg == null ? "null" : JSONObject.quote(errMsg)) + ")", false);
    }
    // Each document serializes creates, replacements and clears. A late write cannot overtake cleanup.
    private CompletableFuture<Void> style(Document doc, boolean preview, String text, BooleanSupplier valid) {
        CompletableFuture<Void> update = doc.styles.handleAsync((ignored, failure) -> null, loop).thenComposeAsync(ignored -> {
            if (!valid.getAsBoolean()) return failed(new CancellationException());
            String sheet = preview ? doc.previewSheet : doc.sheet;
            if (sheet == null && text.isEmpty()) return CompletableFuture.completedFuture(null);
            if (doc.styleUnavailable) return failed(new PickerException(PickerException.Reason.STYLE_UNAVAILABLE, "Chrome 未提供独立样式表"));
            CompletableFuture<String> obtain;
            if (sheet != null) {
                obtain = CompletableFuture.completedFuture(sheet);
            } else if (!forceSheetVerified) {
                // Verify once per session that CSS.createStyleSheet(force:true) yields distinct inspector sheets.
                obtain = command("CSS.createStyleSheet", object("frameId", doc.frame, "force", true)).thenComposeAsync(first ->
                    command("CSS.createStyleSheet", object("frameId", doc.frame, "force", true)).thenApplyAsync(second -> {
                        String regular = first.optString("styleSheetId"), temporary = second.optString("styleSheetId");
                        if (regular.isEmpty() || temporary.isEmpty() || regular.equals(temporary)) {
                            doc.styleUnavailable = true;
                            throw new PickerException(PickerException.Reason.STYLE_UNAVAILABLE, "Chrome 未提供独立样式表，元素隐藏已跳过");
                        }
                        forceSheetVerified = true;
                        doc.sheet = regular; doc.previewSheet = temporary;
                        return preview ? temporary : regular;
                    }, loop), loop);
            } else {
                obtain = command("CSS.createStyleSheet", object("frameId", doc.frame, "force", true)).thenApplyAsync(created -> {
                    String createdId = created.optString("styleSheetId");
                    if (createdId.isEmpty() || createdId.equals(preview ? doc.sheet : doc.previewSheet)) {
                        doc.styleUnavailable = true;
                        throw new PickerException(PickerException.Reason.STYLE_UNAVAILABLE, "Chrome 未提供独立样式表，元素隐藏已跳过");
                    }
                    if (preview) doc.previewSheet = createdId;
                    else doc.sheet = createdId;
                    return createdId;
                }, loop);
            }
            return obtain.thenComposeAsync(created -> {
                if (!valid.getAsBoolean()) return failed(new CancellationException());
                return command("CSS.setStyleSheetText", object("styleSheetId", created, "text", text)).thenApply(result -> (Void) null);
            }, loop);
        }, loop);
        doc.styles = update; return update;
    }
    private void invalidate(Document doc) {
        doc.epoch++; doc.plan = null;
        for (CompletableFuture<?> request : new ArrayList<>(doc.requests.values())) request.cancel(false);
        doc.requests.clear();
        if (picking == doc) cancelPicker();
        style(doc, false, "", () -> true); style(doc, true, "", () -> true);
    }
    private CompletableFuture<?> retire(Document doc) {
        invalidate(doc); doc.active = false;
        return doc.booted ? evaluate(doc, "dispose()", false) : CompletableFuture.completedFuture(null);
    }
    CompletableFuture<JSONObject> picker(String action, String selector, Consumer<JSONObject> listener) {
        Document doc = picking;
        if ("start".equals(action)) {
            cancelPicker();
            doc = null;
            for (Document candidate : documents.values()) if (candidate.frame.equals(frames.root()) && candidate.booted && allowed(candidate)) { doc = candidate; break; }
            if (doc == null) return failed(new PickerException(PickerException.Reason.ENTRY_NOT_READY, "当前页面的元素隐藏入口尚未就绪，或本站已暂停过滤"));
            picking = doc; pickerListener = listener; pickerPermit = new java.util.concurrent.atomic.AtomicBoolean(true);
        }
        if (doc == null || !current(doc)) return failed(new PickerException(PickerException.Reason.PICKER_ENDED, "元素选择已结束"));
        doc.saving = "save".equals(action);
        Document selected = doc;
        // An untouched editor uses the page's selected element; an explicit empty edit remains invalid.
        String selectorArgument = selector == null ? "undefined" : JSONObject.quote(selector);
        return evaluate(doc, "action(" + JSONObject.quote(action) + "," + selectorArgument + ")", true)
                .thenApply(value -> value instanceof JSONObject ? (JSONObject) value : new JSONObject())
                .whenCompleteAsync((value, error) -> { selected.saving = false; }, loop);
    }
    // The Android dismiss callback revokes saving immediately, before the protocol queue catches up.
    void revokePicker() { java.util.concurrent.atomic.AtomicBoolean permit = pickerPermit; if (permit != null) permit.set(false); }
    void cancelPicker() {
        revokePicker();
        Document doc = picking; picking = null;
        if (doc == null) return;
        doc.saving = false;
        if (pickerListener != null) pickerListener.accept(object("state", "cancelled"));
        pickerListener = null;
        evaluate(doc, "action(\"cancel\",\"\")", false); style(doc, true, "", () -> true);
    }
    CompletableFuture<Void> close() {
        if (cleanup != null) return cleanup;
        stopped = true; enabled = false; cancelPicker();
        cleanup = installation.handle((v, error) -> null).thenComposeAsync(ignored -> {
            if (detached) return CompletableFuture.completedFuture(null);
            List<CompletableFuture<?>> pending = new ArrayList<>();
            for (Document doc : documents.values()) {
                pending.add(documentCleanup(retire(doc)));
                pending.add(documentCleanup(doc.styles));
            }
            documents.clear();
            if (registration != null) pending.add(ignoreAlreadyRemoved(cdp.scripts(session).removeAsync(registration, 8000, false)));
            pending.add(ignoreAlreadyRemoved(command("Runtime.removeBinding", object("name", binding))));
            return CompletableFuture.allOf(pending.toArray(new CompletableFuture<?>[0]));
        }, loop);
        return cleanup;
    }
    // A frame can lose its isolated world or stylesheet before detach is delivered.
    static CompletableFuture<?> documentCleanup(CompletableFuture<?> future) {
        return future.handle((value, error) -> {
            if (error == null || CdpErrors.isGoneTarget(error)) return null;
            Throwable cause = CdpErrors.unwrap(error);
            if (cause instanceof PickerException pe && pe.reason == PickerException.Reason.STYLE_UNAVAILABLE) return null;
            if (cause instanceof CdpErrors.ProtocolException pe && pe.code == -32000) {
                String message = pe.protocolMessage.toLowerCase(Locale.ROOT);
                if (message.contains("cannot find context") || message.contains("execution context was destroyed")
                        || message.contains("no style sheet with given id") || message.contains("no stylesheet with given id")
                        || CdpErrors.isAlreadyRemoved(pe)) return null;
            }
            throw error instanceof CompletionException ce ? ce : new CompletionException(error);
        });
    }

    private static CompletableFuture<?> ignoreAlreadyRemoved(CompletableFuture<?> future) {
        return future.handle((value, error) -> {
            if (error == null || CdpErrors.isAlreadyRemoved(error)) return null;
            throw error instanceof CompletionException ce ? ce : new CompletionException(error);
        });
    }
    void detached() {
        detached = stopped = true; enabled = false; revokePicker(); picking = null; pickerListener = null;
        for (Document doc : documents.values()) {
            doc.active = false; doc.epoch++;
            for (CompletableFuture<?> request : doc.requests.values()) request.cancel(false);
            doc.requests.clear();
        }
        documents.clear(); creating.clear();
    }
    private CompletableFuture<JSONObject> command(String method, JSONObject params) {
        return detached ? failed(new CancellationException()) : cdp.commandAsync(session, method, params, 8000, false);
    }
    private CompletableFuture<Object> evaluate(Document doc, String expression, boolean await) {
        return evaluateSource(doc, pageCall(expression), await);
    }
    private String pageCall(String expression) { return "globalThis[" + JSONObject.quote(key) + "]?." + expression; }
    private CompletableFuture<Object> evaluateSource(Document doc, String source, boolean await) {
        if (detached) return failed(new CancellationException());
        return cdp.commandAsync(session, "Runtime.evaluate", object("expression", source, "uniqueContextId", doc.unique,
                "returnByValue", true, "awaitPromise", await), 8000, false).thenApply(response -> {
            if (response.has("exceptionDetails")) {
                JSONObject error = response.optJSONObject("exceptionDetails").optJSONObject("exception");
                throw new IllegalStateException(error == null ? "页面操作失败" : shortMessage(error.optString("description")));
            }
            JSONObject result = response.optJSONObject("result"); return result == null ? null : result.opt("value");
        });
    }
    static JSONObject object(Object... fields) {
        JSONObject result = new JSONObject();
        try { for (int i = 0; i < fields.length; i += 2) result.put((String) fields[i], fields[i + 1]); }
        catch (Exception error) { throw new IllegalArgumentException(error); } return result;
    }
    private static <T> CompletableFuture<T> failed(Throwable error) {
        CompletableFuture<T> result = new CompletableFuture<>(); result.completeExceptionally(error); return result;
    }
    private static String jsonValue(Object value) {
        String array = new JSONArray().put(value).toString(); return array.substring(1, array.length() - 1);
    }
    private static String shortMessage(String message) {
        if (message == null) return "操作已取消"; return message.substring(0, Math.min(300, message.length()));
    }
}
