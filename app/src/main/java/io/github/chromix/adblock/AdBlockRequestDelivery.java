// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.adblock.AdBlockRequests.Pending;
import io.github.chromix.core.CdpErrors;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/** Delivers decided Fetch actions on the page loop. AdBlockRequests owns their lifetime. */
final class AdBlockRequestDelivery {
    private final AdBlockSession owner;
    private final AdBlockRequests requests;
    private final ScheduledExecutorService timers;

    AdBlockRequestDelivery(AdBlockSession owner, AdBlockRequests requests, ScheduledExecutorService timers) {
        this.owner = owner;
        this.requests = requests;
        this.timers = timers;
    }

    void afterScripts(Pending item, AdBlockRequestAction action, boolean trace,
                      Function<Runnable, CompletableFuture<Void>> prepare) {
        // The main script write can arrive on the CDP writer before registration completes.
        AtomicBoolean queued = new AtomicBoolean();
        Runnable ready = () -> {
            if (queued.compareAndSet(false, true)) owner.dispatch(() -> send(item, action, trace));
        };
        requests.arm(item, timers.schedule(ready, 400, TimeUnit.MILLISECONDS));
        prepare.apply(ready).whenComplete((ignored, error) -> ready.run());
    }

    void send(Pending item, AdBlockRequestAction action, boolean trace) {
        // A target may have detached or reused the ID while the callback was queued.
        if (owner.closed || !requests.send(item)) return;
        AdBlockBrowser.Connection browser = item.key.browser();
        var sent = browser == null
                ? owner.cdp.commandAsync(item.key.session(), action.method, action.params, 3000, false)
                : browser.send(action.method, action.params, 3000);
        sent.whenComplete((response, error) -> owner.dispatch(() -> acknowledge(item, action, trace, error)));
    }

    private void acknowledge(Pending item, AdBlockRequestAction action, boolean trace, Throwable error) {
        if (!requests.finish(item)) return;
        String outcome = error == null ? action.outcome : "failed";
        if (error == null) owner.confirmedRequests++;
        if (trace) DebugFilterRules.request(item.key.session(), item.request.optString("url"), "ack",
                !item.context.root().isEmpty(), !item.request.optString("originURL").isEmpty(),
                !item.context.topUrl().isEmpty(), action.decision.reason(), outcome);
        owner.counts.completed(outcome);
        AdBlockLogDetails.complete(owner.log, item.logId, action.decision, outcome);
        if ("blocked".equals(outcome)) {
            owner.pageLog.blocked(item.logDocument, item.request.optString("url"), item.request.optString("type"),
                    AdBlockLogDetails.primaryRule(action.decision),
                    AdBlockLogDetails.primarySource(action.decision),
                    AdBlockLogDetails.blockedDetails(action.decision));
        }
        if (error == null) return;
        AdBlockBrowser.Connection browser = item.key.browser();
        if (browser == null) owner.releaseFailed(item.key.session(), action.method, error);
        else if (!CdpErrors.isStaleRequest(error)) browser.allow(item.id);
    }

    void forget(String session) {
        requests.drain(session, item -> {
            if (item.needsRelease()) item.key.browser().allow(item.id);
            AdBlockLogDetails.complete(owner.log, item.logId, item.decision, "unknown");
        });
    }
}
