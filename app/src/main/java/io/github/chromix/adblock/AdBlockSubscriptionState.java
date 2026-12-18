// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.adblock.AdBlockPreparation.Result;
import java.util.*;

/** Source metadata is published only after the preparation generation is accepted. */
final class AdBlockSubscriptionState {
    private volatile Map<String, Long> updateDates = Collections.emptyMap();
    private volatile Map<String, Integer> sourceCounts = Collections.emptyMap();
    private final Map<String, String> sourceNotes = new HashMap<>();
    private Set<String> updating = Collections.emptySet();
    private long subscriptionVersion;

    void changed() { subscriptionVersion++; }
    void resetNotes() { sourceNotes.clear(); }
    void dates(Map<String, Long> dates) { updateDates = dates; }

    void begin(Set<String> refresh) {
        updating = refresh;
        refresh.forEach(sourceNotes::remove);
    }

    void finish() { updating = Collections.emptySet(); }

    void failed(String source, String reason) {
        sourceNotes.put(source, "更新失败：" + reason);
    }

    void publish(Result result) {
        AdBlockLists.Batch batch = result.batch();
        if (batch != null) {
            updateDates = result.dates();
            for (String source : batch.refreshed) sourceNotes.remove(source);
            batch.failures.forEach(sourceNotes::put);
        }
        if (result.counts() != null) sourceCounts = result.counts();
    }

    long subscriptionVersion() { return subscriptionVersion; }
    long updatedAt(String url) { return updateDates.getOrDefault(url, 0L); }
    boolean updating(String url) { return updating.contains(url); }
    String sourceNote(String url) { return sourceNotes.getOrDefault(url, ""); }
    int sourceRuleCount(String url) {
        Integer count = sourceCounts.get(url);
        return count == null ? -1 : count;
    }
    long cachedRuleCount() {
        long total = 0;
        for (int count : sourceCounts.values()) total += count;
        return total;
    }
}
