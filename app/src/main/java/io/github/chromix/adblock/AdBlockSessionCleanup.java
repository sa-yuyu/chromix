// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.CdpClient;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Called once under the session lock, after the session has been marked closed. */
final class AdBlockSessionCleanup {
    private AdBlockSessionCleanup() {}

    static void closePreview(AdBlockSession owner, AdBlockFiltering filtering) {
        // The tab observer owns the socket and releases Fetch on detach.
        owner.dispatch(() -> {
            try {
                if (owner.rootTarget != null) owner.rootTarget.detached();
                filtering.forgetRequests(null);
                filtering.close();
            } finally {
                owner.loop.shutdown();
            }
        });
        if (owner.failure != null) owner.cdp.close();
    }

    static void closePage(AdBlockSession owner, AdBlockFiltering filtering, AdBlockSession.FrameTarget root,
                          Supplier<CompletableFuture<?>> closeFrames) {
        CdpClient client = owner.cdp;
        owner.dispatch(() -> {
            // Frame setup may still be queued. Start every cleanup on the loop before waiting for any of them.
            CompletableFuture<?> frames = cleanup(closeFrames);
            CompletableFuture<?> requests = cleanup(() -> { filtering.forgetRequests(null); return null; });
            CompletableFuture<?> filters = cleanup(() -> { filtering.close(); return null; });
            CompletableFuture<?> page = cleanup(() -> root == null ? null : root.closeTarget(client));
            CompletableFuture.allOf(frames, requests, filters, page).whenComplete((value, error) -> {
                if (error != null && owner.failure == null) owner.failure = "页面清理未全部确认，请刷新网页";
                try {
                    if (owner.browser != null) owner.browser.release(owner);
                } finally {
                    try {
                        if (client != null) client.close();
                    } finally {
                        owner.loop.shutdown();
                    }
                }
            });
        });
    }

    private static CompletableFuture<?> cleanup(Supplier<CompletableFuture<?>> action) {
        try {
            CompletableFuture<?> done = action.get();
            return done == null ? CompletableFuture.completedFuture(null) : done;
        } catch (RuntimeException | LinkageError error) {
            return AdBlockFrameTargets.failed(error);
        }
    }
}
