package io.github.chromix.script;


import io.github.chromix.core.ModuleLog;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** Manages script update checks and one-tap / batch update installations. */
public final class ScriptUpdateController {
    public static final class UpdateState {
        public final ScriptStore.Entry original;
        public final ScriptRemote.Check check;
        public final String error;

        public UpdateState(ScriptStore.Entry original, ScriptRemote.Check check, String error) {
            this.original = original;
            this.check = check;
            this.error = error;
        }
    }

    public static final class InstallState {
        public final ScriptStore.Entry entry;
        public final boolean busy;
        public final String message;

        public InstallState(ScriptStore.Entry entry, boolean busy, String message) {
            this.entry = entry;
            this.busy = busy;
            this.message = message;
        }
    }

    private static final class UpdateBatch {
        final Set<String> pending = new HashSet<>();
        final int total;
        int succeeded, failed;

        UpdateBatch(List<UpdateState> offers) {
            for (UpdateState offer : offers) pending.add(offer.original.id);
            total = pending.size();
        }

        boolean active() { return !pending.isEmpty(); }

        void complete(String id, boolean success) {
            if (pending.remove(id)) {
                if (success) succeeded++;
                else failed++;
            }
        }
    }

    private final ScriptStore store;
    private final ScriptRemote remote;
    private final ExecutorService network;
    private final ModuleLog log;
    private final java.util.function.Consumer<Runnable> post;
    private final Runnable onChanged;

    private final Map<String, UpdateState> updates = new HashMap<>();
    private final ScriptInstalls installs = new ScriptInstalls();
    private final List<Future<?>> checks = new ArrayList<>();
    private boolean checking;
    private int checkTotal, checkCompleted, checkGeneration;
    private UpdateBatch updateBatch;
    private String checkSummary = "";

    public ScriptUpdateController(ScriptStore store, ScriptRemote remote, ExecutorService network,
            ModuleLog log, java.util.function.Consumer<Runnable> post, Runnable onChanged) {
        this.store = store;
        this.remote = remote;
        this.network = network;
        this.log = log;
        this.post = post;
        this.onChanged = onChanged;
    }

    public boolean isChecking() { return checking; }

    public boolean isBatchRunning() { return updateBatch != null && updateBatch.active(); }

    public String statusText() {
        return checking ? "正在检查 " + checkCompleted + "/" + checkTotal : checkSummary;
    }

    public String hintText() {
        if (checking) return "点击停止检查";
        if (isBatchRunning()) return "完成后刷新网页生效";
        int failed = 0, skipped = 0;
        for (UpdateState state : updates.values()) {
            if (!state.original.sameContent(store.find(state.original.id))) continue;
            if (state.error != null) failed++;
            else if (state.check.version.isEmpty()) skipped++;
        }
        if (updateBatch != null && updateBatch.failed > 0) return "失败项可点击更新重试";
        List<String> hints = new ArrayList<>();
        if (failed > 0) hints.add(failed + " 个检查失败");
        if (skipped > 0) hints.add(skipped + " 个无法在线检查");
        return String.join(" · ", hints);
    }

    public void prepareForDisplay() {
        installs.clearFinished();
        if (updateBatch != null && !updateBatch.active()) {
            updateBatch = null;
            updateSummary();
        }
    }

    public UpdateState stateFor(ScriptStore.Entry entry) {
        UpdateState st = updates.get(entry.id);
        return st != null && st.original.sameContent(entry) ? st : null;
    }

    public InstallState installFor(ScriptStore.Entry entry) { return installs.forEntry(entry); }

    public ScriptCatalog catalog() {
        return ScriptCatalog.snapshot(store.all(), this::stateFor, this::installFor);
    }

    public int availableCount() { return catalog().available(); }

    private List<UpdateState> readyUpdates() {
        List<UpdateState> offers = new ArrayList<>();
        for (var row : catalog().rows()) if (row.ready()) offers.add(row.update());
        return offers;
    }

    public boolean canInstallUpdates() { return !readyUpdates().isEmpty(); }

    public void updateSummary() {
        if (updateBatch != null) {
            checkSummary = updateBatch.active()
                    ? "正在更新 " + (updateBatch.total - updateBatch.pending.size()) + "/" + updateBatch.total
                    : "已更新 " + updateBatch.succeeded + " 个" + (updateBatch.failed == 0 ? "" : " · " + updateBatch.failed + " 个失败");
            return;
        }
        int available = availableCount();
        boolean checked = updates.values().stream().anyMatch(state -> state.check != null
                && !state.check.version.isEmpty() && state.original.sameContent(store.find(state.original.id)));
        checkSummary = available > 0 ? "发现 " + available + " 个更新"
                : checked ? "检查完成，暂无更新" : "检查完成";
    }

    public void forget(String id) {
        updates.remove(id);
        installs.forget(id);
        updateSummary();
    }

    public void forgetUpdate(String id) {
        updates.remove(id);
        updateSummary();
    }

    public void checkUpdates() {
        if (isBatchRunning()) { onChanged.run(); return; }
        int generation = ++checkGeneration;
        if (checking) {
            for (Future<?> check : checks) check.cancel(true);
            checks.clear();
            checking = false;
            checkSummary = "已停止检查";
            onChanged.run();
            return;
        }
        updateBatch = null;
        List<ScriptStore.Entry> entries = store.all();
        entries.removeIf(installs::busy);
        installs.clearFinished();
        checks.clear();
        updates.clear();
        checking = !entries.isEmpty();
        checkTotal = entries.size();
        checkCompleted = 0;
        checkSummary = entries.isEmpty() ? (store.all().isEmpty() ? "暂无脚本" : "脚本正在更新中") : "正在检查更新";
        onChanged.run();
        for (ScriptStore.Entry entry : entries) checks.add(network.submit(() -> {
            try {
                ScriptRemote.Check result = remote.check(entry.script, entry.sourceUrl);
                post.accept(() -> finishCheck(generation, entry, result, null));
            } catch (Exception failure) {
                post.accept(() -> finishCheck(generation, entry, null, failure));
            }
        }));
    }

    private void finishCheck(int generation, ScriptStore.Entry entry, ScriptRemote.Check result, Exception failure) {
        if (generation != checkGeneration) return;
        if (entry.sameContent(store.find(entry.id))) {
            if (failure != null) scriptFailure(entry, "脚本更新检查失败", failure);
            updates.put(entry.id, new UpdateState(entry, result, failure == null ? null : networkError(failure)));
        }
        if (++checkCompleted == checkTotal) {
            checking = false;
            checks.clear();
            updateSummary();
        }
        onChanged.run();
    }

    public void installAllUpdates() {
        if (checking || isBatchRunning()) return;
        List<UpdateState> offers = readyUpdates();
        if (offers.isEmpty()) return;
        updateBatch = new UpdateBatch(offers);
        for (UpdateState offer : offers) startInstall(offer.original, offer.check, updateBatch);
        updateSummary();
        onChanged.run();
    }

    /** Updates are explicit one-tap actions. All progress and failures stay in the card. */
    public void installUpdate(ScriptStore.Entry expected, ScriptRemote.Check offer) {
        if (updateBatch != null && !updateBatch.active()) updateBatch = null;
        startInstall(expected, offer, null);
    }

    private void startInstall(ScriptStore.Entry expected, ScriptRemote.Check offer, UpdateBatch batch) {
        if (!expected.sameContent(store.find(expected.id))) {
            if (batch != null) batch.complete(expected.id, false);
            else {
                updateSummary();
                onChanged.run();
            }
            return;
        }
        InstallState task = installs.start(expected, offer == null);
        if (task == null) {
            if (batch != null) batch.complete(expected.id, false);
            return;
        }
        if (batch == null) {
            updateSummary();
            onChanged.run();
        }
        network.submit(() -> {
            String stage = "脚本更新下载失败";
            try {
                String address = offer == null ? ScriptRemote.replacementUrl(expected.script, expected.sourceUrl) : offer.downloadUrl;
                UserScript parsed = offer == null ? remote.downloadReplacement(expected.script, address)
                        : remote.downloadUpdate(expected.script, offer);
                String origin = expected.sourceUrl.isEmpty() ? address : expected.sourceUrl;
                stage = "脚本更新安装失败";
                var assets = ScriptDependencies.load(parsed, origin, new ScriptNetwork.Cancellation());
                ScriptStore.Entry installed;
                synchronized (store) {
                    store.installOnline(expected, parsed.source, origin, assets.toString());
                    installed = store.find(expected.id);
                }
                String ver = parsed.version.isEmpty() ? "未声明" : parsed.version;
                String message = offer == null ? "已覆盖安装 " + ver : "已更新至 " + ver + "，刷新网页后生效";
                post.accept(() -> finishInstall(task, batch, installed, message, null));
            } catch (Exception failure) {
                String failedStage = stage;
                post.accept(() -> finishInstall(task, batch, expected, failedStage, failure));
            }
        });
    }

    private void finishInstall(InstallState task, UpdateBatch batch, ScriptStore.Entry result,
                               String detail, Exception failure) {
        String id = task.entry.id;
        boolean success = failure == null;
        String message = success ? detail : "更新失败：" + networkError(failure) + "；点击更新重试";
        ScriptStore.Entry current = store.find(id);
        boolean published = installs.finish(task, result, current, message);
        if (published && !success) scriptFailure(task.entry, detail, failure);
        UpdateState previous = updates.get(id);
        if (previous != null && task.entry.sameContent(previous.original)
                && (published && success || !previous.original.sameContent(current))) {
            updates.remove(id);
        }
        if (batch != null) batch.complete(id, success);
        updateSummary();
        onChanged.run();
    }

    private void scriptFailure(ScriptStore.Entry entry, String stage, Exception failure) {
        log.failure(ModuleLog.Source.SCRIPT, entry == null ? "" : entry.id, stage,
                entry == null ? "" : ModuleLog.scriptName(entry.script.name), failure);
    }

    public static String networkError(Exception failure) {
        if (failure instanceof java.net.SocketTimeoutException) return "连接超时，请重试";
        if (failure instanceof java.net.UnknownHostException) return "无法连接服务器，请检查网络和网址";
        if (failure instanceof javax.net.ssl.SSLException) return "安全连接失败，请检查证书或网址";
        return failure.getMessage() == null ? "下载失败，请重试" : failure.getMessage();
    }
}
