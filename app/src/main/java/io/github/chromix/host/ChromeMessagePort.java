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

/** UI-thread adapter for the R8 contracts verified with the arm64 Chrome 159.0.8154.107 image. */
public final class ChromeMessagePort implements AutoCloseable {
    public interface Listener {
        void ready();
        void receive(byte[] data);
        void disconnected();
    }

    private static native boolean supported();
    private static native int sendToFrame(Object contents, Object root, Object frame, Object payload,
                                           String source, String origin, Object[] ports);
    private static final IdentityHashMap<Object, ChromeMessagePort> owned = new IdentityHashMap<>();
    private static Api api;

    private static Method method(Class<?> type, String name, Class<?>... arguments) throws Exception {
        Method method = type.getDeclaredMethod(name, arguments);
        method.setAccessible(true);
        return method;
    }

    private static final class Api {
        final Class<?> channel;
        final Method pair, post, begin, send, release, pack, text, unpack;
        final Object callback;

        Api(Object contents) throws Exception {
            Class<?> impl = ChromeHost.type(contents, "org.chromium.content.browser.AppWebMessagePort");
            Class<?> payload = ChromeHost.type(contents, "org.chromium.content_public.browser.MessagePayload");
            Class<?> codec = ChromeHost.type(contents, "org.chromium.content.browser.MessagePayloadJni");
            Class<?> marker = ChromeHost.type(contents, "mfl");
            channel = ChromeHost.type(contents, "org.chromium.content_public.browser.MessagePort");
            Class<?> array = Array.newInstance(channel, 0).getClass();
            pair = method(contents.getClass(), "C1");
            post = method(contents.getClass(), "W2", payload, String.class, String.class, array);
            begin = method(impl, "a", marker);
            send = method(impl, "c", payload);
            release = method(impl, "close");
            pack = method(codec, "createFromArrayBuffer", byte[].class);
            text = method(codec, "createFromString", String.class);
            unpack = method(codec, "getAsArrayBuffer", payload);
            callback = HookInstaller.messageCallbackMarker(marker);
            HookInstaller.method(method(impl, "onMessage", payload, array), new HookInstaller.Callback("script_port") {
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

    public static boolean available() {
        try { return supported(); }
        catch (LinkageError unavailable) { return false; }
    }

    public static List<?> frames(Object root) throws Exception {
        return (List<?>) method(root.getClass(), "c").invoke(root);
    }

    public static boolean eligible(Object root, Object frame, String url) throws Exception {
        return frame != null && ChromeHost.nativePointer(frame) != 0 && ChromeHost.active(frame)
                && (root == frame || method(frame.getClass(), "getMainFrame").invoke(frame) == root)
                && url.equals(ChromeHost.frameUrl(frame));
    }

    public void open(Object contents, Object root, Object frame, String page, String offerId,
                     String reply, String ack) throws Exception {
        if (closed || !available() || ChromeHost.incognito(contents) || ChromeHost.mainFrame(contents) != root
                || !ChromeHost.active(root) || !eligible(root, frame, page)) throw new IllegalStateException();
        URI uri = URI.create(page);
        if (uri.getHost() == null || !"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme()))
            throw new IllegalArgumentException();
        String origin = new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(), null, null, null).toASCIIString();
        if (api == null) api = new Api(contents);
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
            else if (sendToFrame(contents, root, frame, payload, "", origin, array) != 0)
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
