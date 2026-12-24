// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.os.Handler;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeMessagePort;
import io.github.chromix.script.ScriptEngine.Instance;
import io.github.chromix.script.ScriptPortFrames.Packet;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** A private body channel for one document and runtime. Control messages stay on CDP. */
final class ScriptBodyPort implements ChromeMessagePort.Listener {
    private static final ConcurrentHashMap<String, Consumer<ScriptFrames.Context>> challenges = new ConcurrentHashMap<>();
    private final ArrayList<String> outstanding = new ArrayList<>();
    private final ScriptPortFrames frames = new ScriptPortFrames();
    private final ChromeMessagePort port = new ChromeMessagePort(this);
    private final Instance owner;
    private final ScriptEngine engine;
    private final Handler main;
    private final ScriptEarlyRuntime.Handle handle;
    private final ScriptFrames.Document document;
    private final String loader;
    private final int epoch, generation;
    private final Runnable expire = () -> failed("timeout", null);
    private ScriptFrames.Context isolated;
    private boolean ready, closed;
    private int pulls, pushes;

    private ScriptBodyPort(Instance owner, ScriptEngine engine, Handler main) {
        this.owner = owner;
        this.engine = engine;
        this.main = main;
        handle = owner.earlyHandle;
        document = handle.context.document;
        loader = document.loader;
        generation = handle.connection.connectionGeneration;
        epoch = owner.epoch;
    }

    static ScriptPortTransfer.Dispatcher dispatcher(Instance instance, ScriptEngine engine, Handler main) {
        return new ScriptPortTransfer.Dispatcher() {
            @Override public boolean submit(Packet packet) {
                return main.post(() -> {
                    if (!packet.live() || instance.transfers.useCdp) { packet.fail(); return; }
                    var doc = instance.earlyHandle.context.document;
                    ScriptBodyPort channel = doc.bodyPort;
                    if (channel != null && !channel.live()) { channel.close(); channel = null; }
                    if (channel == null) {
                        channel = new ScriptBodyPort(instance, engine, main);
                        doc.bodyPort = channel;
                    }
                    if (channel.owner != instance || !channel.frames.add(packet)) { packet.fail(); return; }
                    if (channel.ready) channel.write(packet);
                    else if (!channel.opening) channel.start();
                });
            }
            @Override public void acknowledged(boolean pull) {
                if (io.github.chromix.BuildConfig.DEBUG)
                    android.util.Log.d("ChromixPort", "acknowledged " + (pull ? "pull" : "push"));
            }

            @Override public void discard(Packet packet, boolean timedOut) {
                main.post(() -> {
                    var channel = instance.earlyHandle.context.document.bodyPort;
                    if (channel == null || channel.owner != instance) return;
                    if (timedOut && packet.sent && channel.frames.contains(packet)) channel.failed("ack-timeout", null);
                    else channel.frames.remove(packet);
                });
            }
        };
    }

    static void retire(Instance instance) {
        if (instance.earlyHandle == null) return;
        ScriptBodyPort channel = instance.earlyHandle.context.document.bodyPort;
        if (channel != null && channel.owner == instance) channel.close();
    }

    private boolean live() {
        return !closed && owner.active(epoch) && document.bodyPort == this && handle.live()
                && generation == handle.connection.connectionGeneration && loader.equals(document.loader)
                && (isolated == null || handle.connection.frames.live(isolated))
                && (!handle.connection.incognito || engine.incognitoScriptsAllowed());
    }

    // Called on the CDP reader. Unknown payloads must not create UI work.
    static void observed(String id, ScriptFrames.Context context) {
        var accept = challenges.remove(id);
        if (accept != null) accept.accept(context);
    }

    private boolean opening;
    private void start() {
        opening = true;
        main.postDelayed(expire, 1800);
        try {
            Object wc = owner.contents();
            if (!live() || wc == null || (ChromeHost.incognito(wc) && !engine.incognitoScriptsAllowed()) || loader.isEmpty()
                    || handle.context.uniqueId.isEmpty() || !ChromeMessagePort.available(handle.mainFrame())) {
                close();
                return;
            }
            Object root = ChromeHost.mainFrame(wc);
            if (root == null || !ChromeHost.active(root)) { close(); return; }
            if (handle.mainFrame()) {
                prepare(wc, root, root);
                return;
            }
            var candidates = new ArrayList<>();
            for (Object frame : ChromeMessagePort.frames(root)) {
                if (frame != root && ChromeMessagePort.eligible(root, frame, owner.url)) candidates.add(frame);
                if (candidates.size() > 4) { close(); return; }
            }
            if (candidates.isEmpty()) { close(); return; }
            for (Object frame : candidates) {
                if (closed || isolated != null) break;
                identify(wc, root, frame);
            }
        } catch (Throwable unavailable) { failed("prepare", unavailable); }
    }

    // Correlate Chrome's isolated-world evaluation with the CDP execution context.
    // Matching URLs alone cannot distinguish siblings or same-URL reloads.
    private void identify(Object wc, Object root, Object frame) {
        String id = "port-" + UUID.randomUUID();
        class Match {
            ScriptFrames.Context context;
            boolean evaluated;
            void check() {
                if (!evaluated || context == null || isolated != null || !live()) return;
                if (context.document != document || context.uniqueId.isEmpty()
                        || !handle.context.session.equals(context.session) || !handle.connection.frames.live(context)) return;
                isolated = context;
                clearChallenges();
                prepare(wc, root, frame);
            }
        }
        Match match = new Match();
        outstanding.add(id);
        challenges.put(id, context -> main.post(() -> { match.context = context; match.check(); }));
        String name = JSONObject.quote(handle.connection.wakeBinding);
        engine.evaluate(frame, "(()=>{const b=globalThis[" + name + "];if(typeof b!=='function')return false;b("
                + JSONObject.quote(id) + ");return true;})()", value -> {
            match.evaluated = Boolean.TRUE.equals(value);
            match.check();
        });
    }

    private void prepare(Object wc, Object root, Object target) {
        String offer = UUID.randomUUID().toString();
        String proof = UUID.randomUUID().toString();
        String confirmation = UUID.randomUUID().toString();
        JSONArray args = new JSONArray().put(owner.token).put(offer).put(proof).put(confirmation);
        // callFunctionOn uses the exact runtime object and uniqueContextId.
        engine.evaluateBridge(owner, "preparePort", args, false, result -> {
            try {
                if (!Boolean.TRUE.equals(result) || !live() || !engine.currentInstance(owner)) { close(); return; }
                port.open(wc, root, target, owner.url, offer, proof, confirmation);
            } catch (Throwable failure) { failed("open", failure); }
        });
    }

    @Override public void ready() {
        if (!live()) { close(); return; }
        main.removeCallbacks(expire);
        ready = true;
        for (Packet packet : frames.waiting()) write(packet);
    }

    private void write(Packet packet) {
        try {
            if (!live()) { close(); return; }
            if (!packet.live()) { frames.remove(packet); packet.fail(); return; }
            packet.sent = true;
            port.send(packet.frame);
            if (packet.expected < 0) pulls++; else pushes++;
            packet.frame = null;
        } catch (Throwable failure) { failed("send", failure); }
    }

    @Override public void receive(byte[] data) {
        if (!live()) { close(); return; }
        if (!frames.receive(data)) { failed("receive", null); return; }
        main.removeCallbacks(expire);
        if (frames.awaitingBody()) main.postDelayed(expire, 5000);
    }

    private void clearChallenges() {
        for (String id : outstanding) challenges.remove(id);
        outstanding.clear();
    }

    @Override public void disconnected() { close(); }

    private void failed(String stage, Throwable failure) {
        try {
            ScriptTrace trace = owner.trace();
            if (trace != null && live()) trace.port(stage, ready, pulls, pushes, failure);
        } finally {
            close();
        }
    }

    private void close() {
        if (closed) return;
        closed = true;
        // A page can decline the public offer. Avoid a fresh timeout on every request.
        if (owner.active(epoch) && handle.live()) owner.transfers.useCdp = true;
        if (io.github.chromix.BuildConfig.DEBUG) android.util.Log.d("ChromixPort",
                "closed ready=" + ready + " pulls=" + pulls + " pushes=" + pushes);
        if (document.bodyPort == this) document.bodyPort = null;
        main.removeCallbacks(expire);
        clearChallenges();
        frames.close();
        port.close();
    }
}
