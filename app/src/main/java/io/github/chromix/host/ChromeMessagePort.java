// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import android.os.Handler;
import android.os.Looper;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** UI-thread adapter. Only delivery to a child frame requires a verified native route. */
public final class ChromeMessagePort implements AutoCloseable {
    public interface Listener {
        void ready();
        void receive(byte[] data);
        void disconnected();
    }

    private static native boolean childSupported();
    private static native int sendToFrame(Object contents, Object root, Object frame, Object payload,
                                           String source, String origin, Object[] ports, Method post);
    private static final IdentityHashMap<Object, ChromeMessagePort> owned = new IdentityHashMap<>();
    private static Api api;

    private static final class Api {
        final Method pair = ChromeHostResolver.require("port_pair");
        final Method post = ChromeHostResolver.require("port_post");
        final Method begin = ChromeHostResolver.require("port_begin");
        final Method send = ChromeHostResolver.require("port_send");
        final Method release = ChromeHostResolver.require("port_close");
        final Method pack = ChromeHostResolver.require("port_pack");
        final Method text = ChromeHostResolver.require("port_text");
        final Method unpack = ChromeHostResolver.require("port_unpack");
        final Class<?> channel = pair.getReturnType().getComponentType();
        final Object callback;

        Api() throws ReflectiveOperationException {
            Method receive = ChromeHostResolver.require("port_receive");
            callback = HookInstaller.messageCallbackMarker(begin.getParameterTypes()[0]);
            HookInstaller.method(receive, new HookInstaller.Callback("script_port") {
                @Override protected void beforeCall(HookInstaller.Call call) {
                    ChromeMessagePort owner = owned.get(call.thisObject);
                    if (owner == null) return;
                    call.setResult(null);
                    try { owner.accept(call.thisObject, call.args[0], (Object[]) call.args[1]); }
                    catch (Throwable failure) { owner.close(); }
                }
            });
        }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private Object offer, port;
    private byte[] proof, confirmation;
    private int rejected;
    private boolean closed;

    public ChromeMessagePort(Listener listener) { this.listener = listener; }

    public static boolean available(boolean mainFrame) {
        return ChromeHostResolver.ready() && ChromeHostResolver.stableChrome()
                && supports(mainFrame, ChromeHostResolver::has, ChromeMessagePort::childSupported);
    }

    static boolean supports(boolean mainFrame, Predicate<String> has, BooleanSupplier nativeChild) {
        if (!has.test("port_pair") || !has.test("port_post") || !has.test("port_begin")
                || !has.test("port_send") || !has.test("port_receive") || !has.test("port_close")
                || !has.test("port_pack") || !has.test("port_text") || !has.test("port_unpack")) return false;
        if (mainFrame) return true;
        try {
            return has.test("port_frames") && has.test("port_root") && has.test("frame_evaluate")
                    && nativeChild.getAsBoolean();
        } catch (LinkageError unavailable) { return false; }
    }

    public static List<?> frames(Object root) {
        return (List<?>) ChromeHostResolver.call("port_frames", root);
    }

    public static boolean eligible(Object root, Object frame, String url) throws Exception {
        return frame != null && ChromeHost.nativePointer(frame) != 0 && ChromeHost.active(frame)
                && (root == frame || ChromeHostResolver.call("port_root", frame) == root)
                && url.equals(ChromeHost.frameUrl(frame));
    }

    public void open(Object contents, Object root, Object frame, String page, String offerId,
                     String reply, String ack) throws Exception {
        if (closed || !available(frame == root) || ChromeHost.incognito(contents) || ChromeHost.mainFrame(contents) != root
                || !ChromeHost.active(root) || !eligible(root, frame, page)) throw new IllegalStateException();
        URI uri = URI.create(page);
        if (uri.getHost() == null || !"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme()))
            throw new IllegalArgumentException();
        String origin = new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(), null, null, null).toASCIIString();
        if (api == null) api = new Api();
        proof = reply.getBytes(StandardCharsets.US_ASCII);
        confirmation = ack.getBytes(StandardCharsets.US_ASCII);
        Object[] endpoints = (Object[]) api.pair.invoke(contents);
        offer = endpoints[0];
        Object peer = endpoints[1];
        try {
            subscribe(offer);
            Object[] array = (Object[]) Array.newInstance(api.channel, 1);
            array[0] = peer;
            Object payload = api.text.invoke(null, offerId);
            if (frame == root) api.post.invoke(contents, payload, "", origin, array);
            else if (sendToFrame(contents, root, frame, payload, "", origin, array, api.post) != 0)
                throw new IllegalStateException();
            peer = null;
        } finally { release(peer); }
    }

    private void subscribe(Object endpoint) throws Exception {
        owned.put(endpoint, this);
        api.begin.invoke(endpoint, api.callback);
    }

    private void accept(Object receiver, Object payload, Object[] incoming) throws Exception {
        int count = incoming == null ? 0 : incoming.length;
        try {
            if (closed) return;
            if (receiver == offer) {
                if (port != null) return;
                if (count != 1 || !MessageDigest.isEqual(proof, (byte[]) api.unpack.invoke(null, payload))) {
                    if (++rejected > 4) close();
                    return;
                }
                port = incoming[0];
                subscribe(port);
                send(confirmation);
                proof = confirmation = null;
                release(offer);
                offer = null;
                listener.ready();
            } else if (receiver == port) {
                if (count != 0) close();
                else listener.receive((byte[]) api.unpack.invoke(null, payload));
            }
        } finally {
            if (incoming != null) for (Object endpoint : incoming) if (endpoint != port) release(endpoint);
        }
    }

    public void send(byte[] bytes) throws Exception {
        if (closed || port == null) throw new IllegalStateException();
        api.send.invoke(port, api.pack.invoke(null, (Object) bytes));
    }

    // Avoid destroying a native port on its own message dispatch stack.
    private void release(Object endpoint) {
        if (endpoint == null) return;
        ui.post(() -> {
            try { api.release.invoke(endpoint); }
            catch (Throwable ignored) { }
            owned.remove(endpoint);
        });
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        release(offer);
        release(port);
        offer = port = null;
        proof = confirmation = null;
        listener.disconnected();
    }
}
