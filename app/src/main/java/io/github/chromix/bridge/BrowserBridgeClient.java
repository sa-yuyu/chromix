// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.bridge;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Client side of the dsh-go-browse-use browser bridge (127.0.0.1:8790).
 *
 * <p>This is the protocol half only: a daemon thread long-polls /poll, hands each
 * job to {@link CommandHandler}, then posts the result to /result. The page-side
 * executor will live in a separate class (CdpClient/ChromeHost). The wire shape
 * matches dsh-go-browse-use 1.13.0 plugin/bridge/bridge.cjs.
 *
 * <p>No extension APIs: Android Chrome has no extension subsystem. Chromix acts
 * as the "browser extension" the bridge already knows how to talk to.
 */
public final class BrowserBridgeClient implements AutoCloseable {
    private static final String TAG = "ChromixBrowserBridge";
    private static final String PREF = "chromix_browser_bridge";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_PAIR_CODE = "pair_code";
    private static final String BASE = "http://127.0.0.1:8790";

    /** Executes one dsh-go-browse-use command. Must not touch the main thread. */
    public interface CommandHandler {
        JSONObject handle(String command, JSONObject args) throws Exception;
    }

    private static volatile BrowserBridgeClient current;

    private final Context context;
    private final SharedPreferences prefs;
    private final CommandHandler handler;
    private final String sid;
    private volatile boolean stopping;
    private Thread worker;

    private BrowserBridgeClient(Context context, CommandHandler handler, String sid) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        this.handler = handler;
        this.sid = sid;
    }

    /** Starts once per Chrome process; no-op when a client is already running. */
    public static synchronized void start(Context context, CommandHandler handler) {
        if (current != null) return;
        String sid = "chromix-" + Long.toString(System.currentTimeMillis(), 36);
        BrowserBridgeClient client = new BrowserBridgeClient(context, handler, sid);
        current = client;
        client.worker = new Thread(client::run, "ChromixBrowserBridge");
        client.worker.setDaemon(true);
        client.worker.start();
    }

    /** Stop the current client (e.g. when the settings toggle is turned off). */
    public static synchronized void stop() {
        BrowserBridgeClient client = current;
        current = null;
        if (client != null) client.close();
    }

    /** Call from the settings UI when the user pastes the 6-digit code from the dsh-go panel. */
    public static void submitPairCode(String code) {
        BrowserBridgeClient client = current;
        if (client != null && code != null) client.prefs.edit().putString(KEY_PAIR_CODE, code.trim()).apply();
    }

    @Override public void close() {
        stopping = true;
        if (worker != null) worker.interrupt();
        synchronized (BrowserBridgeClient.class) { if (current == this) current = null; }
    }

    private boolean hasToken() { return !prefs.getString(KEY_TOKEN, "").isEmpty(); }

    private void run() {
        long backoff = 1000;
        while (!stopping) {
            try {
                if (!hasToken() && !tryPair()) { sleep(backoff); backoff = Math.min(backoff * 2, 8000); continue; }
                JSONObject job = poll();
                backoff = 1000;
                if (job == null) continue;
                String id = job.optString("id", "");
                String cmd = job.optString("cmd", "");
                JSONObject args = job.optJSONObject("args");
                if (args == null) args = new JSONObject();
                try {
                    JSONObject data = handler.handle(cmd, args);
                    postResult(id, true, data, null);
                } catch (Throwable failure) {
                    postResult(id, false, null, failure.getMessage() == null ? failure.toString() : failure.getMessage());
                }
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
            catch (Throwable failure) {
                Log.d(TAG, "bridge unavailable: " + failure.getMessage());
                sleep(backoff);
                backoff = Math.min(backoff * 2, 8000);
            }
        }
    }

    private boolean tryPair() throws Exception {
        JSONObject body = new JSONObject();
        String code = prefs.getString(KEY_PAIR_CODE, "");
        body.put("code", code);
        body.put("sid", sid);
        if (code.isEmpty()) body.put("auto", true);
        HttpResult response = request("POST", "/pair", body, null, 8000);
        if (response.code == 200 && response.json.optString("token", "").length() > 0) {
            prefs.edit().putString(KEY_TOKEN, response.json.getString("token")).remove(KEY_PAIR_CODE).apply();
            return true;
        }
        return false;
    }

    /** 25s server-long-poll. Returns null on 204/idle. */
    private JSONObject poll() throws Exception {
        String path = "/poll?sid=" + URLEncoder.encode(sid, "UTF-8") + "&v=chromix&n=Chromix";
        HttpResult response = request("GET", path, null, prefs.getString(KEY_TOKEN, ""), 35000);
        if (response.code == 204) return null;
        if (response.code == 403) {
            // invalid/expired token: drop it, next loop re-pairs via pair code.
            prefs.edit().remove(KEY_TOKEN).apply();
            return null;
        }
        if (response.code != 200) throw new IllegalStateException("poll HTTP " + response.code);
        return response.json;
    }

    private void postResult(String id, boolean ok, JSONObject data, String error) throws Exception {
        JSONObject body = new JSONObject().put("id", id).put("ok", ok);
        if (ok) body.put("data", data == null ? new JSONObject() : data);
        else body.put("error", error == null ? "error" : error);
        request("POST", "/result", body, prefs.getString(KEY_TOKEN, ""), 8000);
    }

    private static final class HttpResult {
        final int code; final JSONObject json;
        HttpResult(int code, JSONObject json) { this.code = code; this.json = json; }
    }

    private HttpResult request(String method, String path, JSONObject body, String token, int timeoutMs) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(BASE + path).openConnection();
        connection.setConnectTimeout(2000);
        connection.setReadTimeout(timeoutMs);
        connection.setRequestMethod(method);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("Origin", "chrome-extension://chromix");
        if (token != null && !token.isEmpty()) connection.setRequestProperty("x-bb-token", token);
        if (body != null) {
            connection.setDoOutput(true);
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = connection.getOutputStream()) { out.write(bytes); }
        }
        int code = connection.getResponseCode();
        InputStream in = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
        String text = in == null ? "" : readAll(in);
        connection.disconnect();
        JSONObject json = new JSONObject();
        if (!text.trim().isEmpty()) try { json = new JSONObject(text); } catch (Exception ignored) { }
        return new HttpResult(code, json);
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192]; int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        return out.toString(StandardCharsets.UTF_8.name());
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
}
