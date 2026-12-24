// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import android.content.pm.ApplicationInfo;
import android.os.SystemClock;
import io.github.chromix.BuildConfig;
import io.github.chromix.R;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.ModuleLog;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONObject;

/** Runs on the rules executor. Only a successful replacement transfers engine ownership. */
final class AdBlockPreparation {
    private final ApplicationInfo module;
    private final AdBlockLists lists;
    private final File snapshot;
    private final AdBlockService.SnapshotWriter snapshotWriter;
    private final ModuleLog log;

    AdBlockPreparation(ApplicationInfo module, AdBlockLists lists, File snapshot,
                       AdBlockService.SnapshotWriter snapshotWriter, ModuleLog log) {
        this.module = module;
        this.lists = lists;
        this.snapshot = snapshot;
        this.snapshotWriter = snapshotWriter;
        this.log = log;
    }

    record Progress(int message, int done, int total) {
        Progress(int message) { this(message, 0, 0); }
    }

    record Request(long generation, JSONObject config, Set<String> refresh, AdBlockEngine previous,
                   String previousVersion, String configKey, String rulesKey, boolean sameConfig, boolean sameRules) {}

    enum Kind { CONFIGURE, UNCHANGED, REPLACE, CACHE_ONLY, FAILED }

    enum Stage { CACHE, LISTS, COMPILE, COMMIT, SNAPSHOT }

    record Result(Kind kind, AdBlockEngine candidate, AdBlockLists.Batch batch, String version,
                  Map<String, Long> dates, Map<String, Integer> counts, long listMs, Throwable failure, Stage stage) {
        void discard() {
            if (candidate != null) candidate.close();
        }
    }

    Result run(Request request, BooleanSupplier current, Consumer<Progress> progress) {
        AdBlockEngine candidate = null;
        Stage stage = Stage.CACHE;
        try {
            check(current);
            JSONObject next = request.config;
            boolean enabled = next.optBoolean("enabled");
            String cacheVersion = lists.snapshotVersion();
            // The cache may have committed even if the last engine publication failed.
            boolean reusable = enabled && request.previous != null && !request.previous.isUnavailable()
                    && cacheVersion.equals(request.previousVersion);
            if (reusable && request.refresh.isEmpty() && request.sameRules) {
                return new Result(Kind.CONFIGURE, null, null, cacheVersion, null, null, 0, null, stage);
            }
            AdBlockListDirectives planner = new AdBlockListDirectives();
            if (enabled && request.previous == null && request.refresh.isEmpty() && snapshot.isFile()) {
                candidate = new AdBlockEngine(module, planner);
                try {
                    candidate.restore(snapshot, snapshotKey(request.rulesKey, cacheVersion), next);
                } catch (Exception miss) {
                    candidate.close();
                    candidate = null;
                }
            }
            check(current);
            long start = SystemClock.elapsedRealtime();
            stage = Stage.LISTS;
            AdBlockLists.Batch batch = candidate != null ? new AdBlockLists.Batch(Map.of())
                    : lists.prepare(next, request.refresh, current, planner, true,
                            (done, total) -> progress.accept(new Progress(R.string.progress_download, done, total)));
            check(current);
            long listMs = SystemClock.elapsedRealtime() - start;
            if (reusable && request.sameConfig && !batch.contentChanged && !request.previous.isUnavailable()) {
                stage = Stage.COMMIT;
                String version = lists.commit(batch, current);
                return new Result(Kind.UNCHANGED, null, batch, version, lists.updateDates(), null, listMs, null, stage);
            }
            stage = Stage.COMPILE;
            progress.accept(new Progress(R.string.progress_start));
            if (candidate == null) {
                candidate = new AdBlockEngine(module, planner);
                JSONObject compileConfig = BuildConfig.DEBUG ? DebugSubscription.forCompile(next, batch.lists) : next;
                candidate.prepare(compileConfig, batch.lists, (step, total) -> progress.accept(step <= total
                        ? new Progress(R.string.progress_count, step, total) : new Progress(R.string.progress_index)));
            }
            check(current);
            stage = Stage.COMMIT;
            String version = candidate.snapshotHit ? cacheVersion : lists.commit(batch, current);
            Map<String, Long> dates = lists.updateDates();
            Map<String, Integer> counts = sourceCounts(candidate.status);
            if (!enabled) return new Result(Kind.CACHE_ONLY, null, batch, version, dates, counts, listMs, null, stage);
            check(current);
            if (!candidate.snapshotHit && batch.failures.isEmpty() && !(BuildConfig.DEBUG && DebugFilterRules.active())) {
                stage = Stage.SNAPSHOT;
                saveSnapshot(candidate, request.rulesKey, version, current);
            }
            check(current);
            Result result = new Result(Kind.REPLACE, candidate, batch, version, dates, counts, listMs, null, stage);
            candidate = null;
            return result;
        } catch (Exception | LinkageError failure) {
            return new Result(Kind.FAILED, null, null, null, null, null, 0, failure, stage);
        } finally {
            if (candidate != null) candidate.close();
        }
    }

    private static void check(BooleanSupplier current) {
        if (!current.getAsBoolean()) throw new CancellationException();
    }

    private static Map<String, Integer> sourceCounts(JSONObject status) {
        Map<String, Integer> counts = new HashMap<>();
        JSONObject sources = status.optJSONObject("sourceCounts");
        if (sources != null) {
            var keys = sources.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                counts.put(key, sources.optInt(key, 0));
            }
        }
        return counts;
    }

    private void saveSnapshot(AdBlockEngine candidate, String rules, String version, BooleanSupplier current) throws Exception {
        try {
            snapshotWriter.save(candidate, snapshot, snapshotKey(rules, version));
        } catch (TimeoutException | InterruptedException busy) {
            // A native write can still occupy the worker used for live decisions.
            throw busy;
        } catch (Exception error) {
            if (current.getAsBoolean()) log.trace(ModuleLog.Source.ADBLOCK, ModuleLog.Level.WARN, "AD-SNAPSHOT",
                    0, -1, "规则快照写入失败", "已降级", "stage=SNAPSHOT " + CdpErrors.fields(error));
        }
    }

    private String snapshotKey(String rules, String version) throws Exception {
        String input = module.sourceDir + "\n" + new java.io.File(module.sourceDir).lastModified()
                + "\n2\n" + version + "\n" + rules;
        return android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256")
                .digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)), android.util.Base64.NO_WRAP);
    }
}
