// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.adblock.AdBlockRequests.RequestKey;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Browser Fetch pauses awaiting a child frame tree. All transitions run on the page loop. */
final class AdBlockInitialRequests {
    private static final class Waiting {
        final AdBlockFrames frames;
        final Runnable resume;
        ScheduledFuture<?> timeout;

        Waiting(AdBlockFrames frames, Runnable resume) {
            this.frames = frames;
            this.resume = resume;
        }
    }

    private final ScheduledExecutorService loop;
    private final Map<RequestKey, Waiting> waiting = new HashMap<>();

    AdBlockInitialRequests(ScheduledExecutorService loop) {
        this.loop = loop;
    }

    int size() { return waiting.size(); }
    boolean contains(RequestKey key) { return waiting.containsKey(key); }

    void await(RequestKey key, AdBlockFrames frames, Runnable resume) {
        if (waiting.containsKey(key)) return;
        Waiting item = new Waiting(frames, resume);
        // Schedule before reserving capacity so rejection leaves nothing for shutdown to release.
        item.timeout = loop.schedule(() -> {
            if (waiting.remove(key, item)) key.browser().allow(key.id());
        }, AdBlockFrames.EARLY_RESOURCE_MS, TimeUnit.MILLISECONDS);
        waiting.put(key, item);
    }

    void treeReady(AdBlockFrames frames) { drain(frames, true); }
    void detached(AdBlockFrames frames) { drain(frames, false); }
    void close() { drain(null, false); }

    private void drain(AdBlockFrames frames, boolean ready) {
        var iterator = waiting.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            Waiting item = entry.getValue();
            if (frames != null && frames != item.frames) continue;
            RequestKey key = entry.getKey();
            iterator.remove();
            item.timeout.cancel(false);
            if (ready) item.resume.run();
            else key.browser().allow(key.id());
        }
    }
}
