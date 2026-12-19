// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.CdpTargets;


import io.github.chromix.core.CdpErrors;
import java.util.*;
import java.util.concurrent.*;

/** Session-owned iframe attachments. Never suspend page execution for module initialization. */
final class AdBlockFrameTargets {
    interface Transport {
        CompletableFuture<?> command(String session, String method, Map<String, Object> params);
        void abort();
    }
    interface Registrations {
        CompletableFuture<?> prepare(String session, String parent, String frame);
        default CompletableFuture<?> prepare(String session, String parent, String frame, String type, String url) {
            return prepare(session, parent, frame);
        }
        CompletableFuture<?> remove(String session);
        void detached(String session);
    }
    private static final Map<String, Object> ENABLE = Map.of(
            "autoAttach", true,
            "waitForDebuggerOnStart", false,
            "flatten", true,
            "filter", List.of(
                    Map.of("type", "iframe", "exclude", false),
                    Map.of("type", "service_worker", "exclude", false),
                    Map.of("type", "shared_worker", "exclude", false),
                    Map.of("exclude", true)
            )
    );
    private static final Set<String> SUPPORTED_TYPES = Set.of("iframe", "worker", "service_worker", "shared_worker");
    private static final Map<String, Object> DISABLE = Map.of("autoAttach", false, "waitForDebuggerOnStart", false, "flatten", true);
    private final Transport transport;
    private final Registrations registrations;
    private final ScheduledExecutorService loop;
    private final Map<String, Lease> children = new LinkedHashMap<>();
    private final long timeout;
    private boolean enabled, accepting, closed;
    private CompletableFuture<?> rootOperation = CompletableFuture.completedFuture(null);
    volatile int connected, waiting;
    volatile long failures, released;
    private final class Lease implements CdpTargets.Link {
        @Override public String session() { return session; }
        @Override public String parent() { return parent; }
        final String session, parent;
        final boolean isIframe;
        boolean retiring, counted, ready, detached, waitingForDebugger;
        ScheduledFuture<?> deadline;
        CompletableFuture<Void> retirement;
        Lease(String session, String parent, boolean isIframe, boolean paused) {
            this.session = session; this.parent = parent; this.isIframe = isIframe; waitingForDebugger = paused;
        }
    }
    AdBlockFrameTargets(Transport transport, Registrations registrations, ScheduledExecutorService loop, long timeout) {
        this.transport = transport; this.registrations = registrations; this.loop = loop; this.timeout = timeout;
    }
    CompletableFuture<?> enable() {
        if (closed || enabled) return rootOperation;
        enabled = true;
        rootOperation = rootOperation.handle((v, error) -> null).thenComposeAsync(v -> {
            if (closed || !enabled) return CompletableFuture.completedFuture(null);
            accepting = true;
            return send("", "Target.setAutoAttach", ENABLE);
        }, loop).whenCompleteAsync((v, error) -> {
            if (error != null) { failures++; accepting = enabled = false; transport.abort(); }
        }, loop);
        return rootOperation;
    }
    void attached(String session, String parent, String type, String frame, boolean paused) {
        attached(session, parent, type, frame, "", paused);
    }
    void attached(String session, String parent, String type, String frame, String url, boolean paused) {
        if (session.isEmpty() || children.containsKey(session)) return;
        Lease lease = new Lease(session, parent, "iframe".equals(type), paused);
        children.put(session, lease);
        if (closed || !accepting || !SUPPORTED_TYPES.contains(type) || children.size() > 48
                || !parent.isEmpty() && (!children.containsKey(parent) || children.get(parent).retiring)) {
            retire(lease); return;
        }
        waiting++; lease.counted = true;
        lease.deadline = loop.schedule(() -> {
            if (!lease.retiring) { failures++; retire(lease); }
        }, timeout, TimeUnit.MILLISECONDS);
        // An unexpected paused attachment is resumed immediately, before any module work.
        CompletableFuture<?> resume = resume(lease);
        CompletableFuture<?> prepared;
        try { prepared = registrations.prepare(session, parent, frame, type, url); }
        catch (RuntimeException error) { prepared = failed(error); }
        // prepare() creates parent state synchronously. Arm nested attachment for iframes without waiting
        // for network/script/style preparation, since children are now free to execute.
        CompletableFuture<?> nested = "iframe".equals(type) ? send(session, "Target.setAutoAttach", ENABLE)
                : CompletableFuture.completedFuture(null);
        CompletableFuture.allOf(resume, prepared, nested).whenCompleteAsync((v, error) -> {
            if (lease.retiring) return;
            if (error != null) { failures++; retire(lease); return; }
            lease.deadline.cancel(false); lease.deadline = null;
            waiting--; connected++; lease.ready = true;
        }, loop);
    }
    private CompletableFuture<?> resume(Lease lease) {
        if (!lease.waitingForDebugger) return CompletableFuture.completedFuture(null);
        return send(lease.session, "Runtime.runIfWaitingForDebugger", Map.of())
                .whenCompleteAsync((v, error) -> {
                    if (error == null || lease.detached || isGoneTargetError(error)) lease.waitingForDebugger = false;
                    else transport.abort();
                }, loop);
    }
    void detached(String session) {
        CdpTargets.detachSubtree(session, children).forEach((id, lease) -> {
            if (lease == null) return;
            lease.detached = true;
            releaseLease(lease);
            registrations.detached(id);
            if (lease.retirement != null) lease.retirement.complete(null);
        });
    }

    private void forget(Lease lease) {
        if (children.remove(lease.session, lease)) releaseLease(lease);
    }

    private void releaseLease(Lease lease) {
        if (lease.counted) {
            if (!lease.ready) waiting--; else connected--;
            lease.counted = false;
        }
        if (lease.deadline != null) { lease.deadline.cancel(false); lease.deadline = null; }
        lease.retiring = true;
    }
    void retire(String session) {
        Lease lease = children.get(session);
        if (lease != null) retire(lease);
    }
    private CompletableFuture<Void> retire(Lease lease) {
        if (lease.retirement != null) return lease.retirement;
        if (lease.counted) {
            if (!lease.ready) waiting--; else connected--;
            lease.counted = false;
        }
        if (lease.deadline != null) { lease.deadline.cancel(false); lease.deadline = null; }
        lease.retiring = true;
        lease.retirement = new CompletableFuture<>();
        // Resume first: cleanup or protocol failure must never keep a document suspended.
        CompletableFuture<?> resume = resume(lease);
        List<CompletableFuture<?>> descendants = new ArrayList<>();
        for (Lease child : new ArrayList<>(children.values()))
            if (child.parent.equals(lease.session)) descendants.add(retire(child));
        CompletableFuture<?> cleanup;
        try { cleanup = registrations.remove(lease.session); }
        catch (RuntimeException error) { cleanup = failed(error); }
        if (!lease.isIframe) cleanup = cleanup.handle((v, e) -> null);
        ScheduledFuture<?> deadline = loop.schedule(() -> {
            if (!lease.retirement.isDone()) {
                failures++;
                transport.abort();
                forget(lease);
                lease.retirement.completeExceptionally(new TimeoutException("iframe cleanup"));
            }
        }, timeout, TimeUnit.MILLISECONDS);
        // Disabling auto-attach detaches descendants immediately. Remove their registrations first.
        CompletableFuture.allOf(resume, cleanup, CompletableFuture.allOf(descendants.toArray(new CompletableFuture<?>[0])))
                .thenComposeAsync(v -> lease.detached || !lease.isIframe ? CompletableFuture.completedFuture(null)
                        : send(lease.session, "Target.setAutoAttach", DISABLE), loop)
                .thenComposeAsync(v -> lease.detached ? CompletableFuture.completedFuture(null)
                        : send(lease.parent, "Target.detachFromTarget", Map.of("sessionId", lease.session)), loop)
                .whenCompleteAsync((v, error) -> {
                    deadline.cancel(false); forget(lease); released++;
                    if (error == null || lease.detached || isGoneTargetError(error)) {
                        lease.retirement.complete(null);
                    } else if (!lease.retirement.isDone()) {
                        // An externally detached frame already released its pause and registrations.
                        failures++; transport.abort(); lease.retirement.completeExceptionally(error);
                    }
                }, loop);
        return lease.retirement;
    }
    CompletableFuture<?> disable() {
        accepting = enabled = false;
        List<CompletableFuture<?>> all = new ArrayList<>();
        // Reject new admissions immediately; keep sessions alive until their registrations are removed.
        for (Lease child : new ArrayList<>(children.values())) all.add(retire(child));
        all.add(rootOperation);
        rootOperation = CompletableFuture.allOf(all.toArray(new CompletableFuture<?>[0]))
                .thenComposeAsync(v -> send("", "Target.setAutoAttach", DISABLE), loop)
                .whenCompleteAsync((v, error) -> { if (error != null) { failures++; transport.abort(); } }, loop);
        return rootOperation;
    }
    CompletableFuture<?> close() { closed = true; return disable(); }
    private CompletableFuture<?> send(String session, String method, Map<String, Object> params) {
        try { return transport.command(session, method, params); }
        catch (RuntimeException error) { return failed(error); }
    }
    private static boolean isGoneTargetError(Throwable error) {
        return CdpErrors.isGoneTarget(error);
    }
    static <T> CompletableFuture<T> failed(Throwable error) {
        CompletableFuture<T> future = new CompletableFuture<>(); future.completeExceptionally(error); return future;
    }
}
