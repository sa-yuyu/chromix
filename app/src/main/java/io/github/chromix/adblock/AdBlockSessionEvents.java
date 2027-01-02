// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONObject;

/** CDP and browser Fetch events share one backlog per page, separate from pending requests. */
final class AdBlockSessionEvents {
    enum Result { IGNORED, QUEUED, FULL, REJECTED }

    private enum Kind { TARGET, PAGE, SHARED, OTHER }
    private static final int LIMIT = 2048;
    private final AtomicInteger queued = new AtomicInteger();
    private final Executor loop;
    private final BooleanSupplier closed;
    private final Consumer<JSONObject> deliver;

    AdBlockSessionEvents(Executor loop, BooleanSupplier closed, Consumer<JSONObject> deliver) {
        this.loop = loop;
        this.closed = closed;
        this.deliver = deliver;
    }

    Result offer(JSONObject message, boolean preview) {
        String method = message.optString("method");
        Kind kind = switch (method) {
            case "Target.attachedToTarget", "Target.detachedFromTarget", "Inspector.detached" -> Kind.TARGET;
            case "Runtime.bindingCalled", "Runtime.executionContextCreated", "Runtime.executionContextDestroyed",
                    "Runtime.executionContextsCleared" -> Kind.PAGE;
            case "Fetch.requestPaused", "Page.navigatedWithinDocument", "Network.requestWillBeSent",
                    "Network.loadingFinished", "Network.loadingFailed" -> Kind.SHARED;
            default -> method.startsWith("Page.frame") ? Kind.SHARED : Kind.OTHER;
        };
        if (kind == Kind.OTHER || (preview && kind != Kind.SHARED)) return Result.IGNORED;
        return offer(() -> {
            // Attach/detach still participates in frame cleanup while the session is closing.
            if (kind == Kind.TARGET || !closed.getAsBoolean()) deliver.accept(message);
        });
    }

    Result offer(Runnable action) {
        if (queued.incrementAndGet() > LIMIT) {
            queued.decrementAndGet();
            return Result.FULL;
        }
        try {
            loop.execute(() -> {
                queued.decrementAndGet();
                action.run();
            });
            return Result.QUEUED;
        } catch (RejectedExecutionException ignored) {
            queued.decrementAndGet();
            return Result.REJECTED;
        }
    }
}
