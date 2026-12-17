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
    private final Map<String, InstallState> installs = new HashMap<>();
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
        installs.entrySet().removeIf(entry -> !entry.getValue().busy);
        if (updateBatch != null && !updateBatch.active()) {
            updateBatch = null;
            updateSummary();
        }
    }

    public UpdateState stateFor(ScriptStore.Entry entry) {
        UpdateState st = updates.get(entry.id);
        if (st != null && !st.original.sameContent(entry)) {
            updates.remove(entry.id);
            return null;
        }
        return st;
    }

    public InstallState installFor(ScriptStore.Entry entry) {
        InstallState install = installs.get(entry.id);
        if (install != null && !install.busy && !install.entry.sameContent(entry)) {
            installs.remove(entry.id);
            return null;
        }
        return install;
    }

    public int availableCount() { return availableUpdates().size(); }

    private List<UpdateState> availableUpdates() {
        List<UpdateState> offers = new ArrayList<>();
        for (UpdateState update : updates.values()) {
            InstallState installing = installs.get(update.original.id);
            if (update.check != null && update.check.available() && (installing == null || !installing.busy)
                    && update.original.sameContent(store.find(update.original.id))) {
                offers.add(update);
            }
        }
        return offers;
    }

    public void updateSummary() {
        if (updateBatch != null) {
            checkSummary = updateBatch.active()
                    ? "正在更新 " + (updateBatch.total - updateBatch.pending.size()) + "/" + updateBatch.total
                    : "已更新 " + updateBatch.succeeded + " 个" + (updateBatch.failed == 0 ? "" : " · " + updateBatch.failed + " 个失败");
            return;
        }
        int available = availableUpdates().size();
        boolean checked = updates.values().stream().anyMatch(state -> state.check != null && !state.check.version.isEmpty());
        checkSummary = available > 0 ? "发现 " + available + " 个更新"
                : checked ? "检查完成，暂无更新" : "检查完成";
    }

    public void forget(String id) {
        updates.remove(id);
        installs.remove(id);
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
        entries.removeIf(entry -> installs.containsKey(entry.id) && installs.get(entry.id).busy);
        installs.entrySet().removeIf(entry -> !entry.getValue().busy);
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
        List<UpdateState> offers = availableUpdates();
        if (offers.isEmpty()) return;
        updateBatch = new UpdateBatch(offers);
        for (UpdateState offer : offers) installUpdate(offer.original, offer.check);
        updateSummary();
        onChanged.run();
    }

    /** Updates are explicit one-tap actions. All progress and failures stay in the card. */
    public void installUpdate(ScriptStore.Entry expected, ScriptRemote.Check offer) {
        InstallState active = installs.get(expected.id);
        if (active != null && active.busy) return;
        if (!expected.sameContent(store.find(expected.id))) {
            updates.remove(expected.id);
            completedUpdate(expected.id, false);
            return;
        }
        if (updateBatch != null && !updateBatch.active()) updateBatch = null;
        installs.put(expected.id, new InstallState(expected, true,
                offer == null ? "正在重新下载并覆盖安装…" : "正在下载并安装更新…"));
        updateSummary();
        onChanged.run();
        network.submit(() -> {
            try {
                String address = offer == null ? ScriptRemote.replacementUrl(expected.script, expected.sourceUrl) : offer.downloadUrl;
                UserScript parsed = offer == null ? remote.downloadReplacement(expected.script, address)
                        : remote.downloadUpdate(expected.script, offer);
                String origin = expected.sourceUrl.isEmpty() ? address : expected.sourceUrl;
                ScriptStore.Entry installed;
                try {
                    var assets = ScriptDependencies.load(parsed, origin, new ScriptNetwork.Cancellation());
                    synchronized (store) {
                        store.installOnline(expected, parsed.source, origin, assets.toString());
                        installed = store.find(expected.id);
                    }
                } catch (Exception failure) {
                    post.accept(() -> updateFailed(expected, "脚本更新安装失败", failure));
                    return;
                }
                post.accept(() -> {
                    String ver = parsed.version.isEmpty() ? "未声明" : parsed.version;
                    if (installed != null && installed.sameContent(store.find(expected.id))) {
                        installs.put(expected.id, new InstallState(installed, false,
                                offer == null ? "已覆盖安装 " + ver : "已更新至 " + ver + "，刷新网页后生效"));
                    } else {
                        installs.remove(expected.id);
                    }
                    updates.remove(expected.id);
                    completedUpdate(expected.id, true);
                });
            } catch (Exception failure) {
                post.accept(() -> updateFailed(expected, "脚本更新下载失败", failure));
            }
        });
    }

    private void updateFailed(ScriptStore.Entry expected, String stage, Exception failure) {
        ScriptStore.Entry current = store.find(expected.id);
        boolean same = expected.sameContent(current);
        if (same) scriptFailure(expected, stage, failure);
        if (current == null) installs.remove(expected.id);
        else installs.put(expected.id, new InstallState(current, false,
                "更新失败：" + networkError(failure) + (same ? "；点击更新重试" : "")));
        if (!same) updates.remove(expected.id);
        completedUpdate(expected.id, false);
    }

    private void completedUpdate(String id, boolean success) {
        if (updateBatch != null) updateBatch.complete(id, success);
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
