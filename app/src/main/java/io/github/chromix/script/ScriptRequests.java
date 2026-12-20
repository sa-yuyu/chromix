// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.content.Context;
import android.content.Intent;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.script.ScriptEngine.Instance;
import io.github.chromix.script.ScriptEngine.OwnedTab;
import java.lang.ref.WeakReference;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Dispatches authorized GM requests on the main thread. */
final class ScriptRequests {
    private final ScriptEngine engine;
    private final ScriptStore store;
    private final ScriptTransfers transfers;
    private final Context context;
    private final ModuleLog log;
    private ScriptNotifications notifications;

    ScriptRequests(ScriptEngine engine, ScriptStore store, ScriptTransfers transfers, Context context, ModuleLog log) {
        this.engine = engine;
        this.store = store;
        this.transfers = transfers;
        this.context = context;
        this.log = log;
    }

    void leave(Instance instance, boolean stopped) {
        if (notifications != null) notifications.leave(instance, stopped);
    }

    void close() {
        if (notifications != null) notifications.close();
    }

    void notificationIntent(Intent intent) {
        if (notifications != null) notifications.intent(intent);
    }

    void drain(Instance instance) throws Exception {
        if (notifications != null) notifications.prune(id -> {
            ScriptStore.Entry entry = store.find(id); return entry != null && entry.enabled;
        }, store.incognitoScripts());
        transfers.drain(instance);
        java.util.Iterator<Map.Entry<String, OwnedTab>> tabs = instance.tabs.entrySet().iterator();
        while (tabs.hasNext()) {
            Map.Entry<String, OwnedTab> tab = tabs.next();
            if (ScriptBrowser.closed(tab.getValue().tab.get())) {
                instance.replies.add(new JSONObject().put("event", "tabClosed").put("tab", tab.getKey()));
                tabs.remove();
            }
        }
    }

    void handle(Instance session, JSONObject request) throws Exception {
        String id = request.getString("id"), scriptId = request.getString("script"), op = request.getString("op");
        long sequence = Long.parseLong(id);
        if (!session.accept(sequence)) return;
        JSONObject reply = new JSONObject().put("id", id);
        try {
            ScriptStore.Entry entry = engine.authorized(session, scriptId);
            if (entry == null) throw new IllegalStateException("脚本已停用、修改或删除");
            ScriptOperation operation = ScriptOperation.authorize(op, entry.script);
            JSONObject data = request.getJSONObject("data");
            // Asynchronous handlers own delivery. Only synchronous handlers reach the common reply queue.
            switch (operation) {
                case COOKIE -> { engine.cookieRequest(session, entry, data, reply); return; }
                case VALUES -> {
                    JSONObject set = data.getJSONObject("set");
                    JSONArray remove = data.getJSONArray("remove");
                    ScriptOperation.checkValues(entry.script, set.length() > 0, remove.length() > 0);
                    session.values.write(store, scriptId, set, remove, reply);
                    engine.wakeSessionsForValues(scriptId, session);
                    if (data.optBoolean("confirm")) {
                        session.earlyHandle.connection.confirmValues(session, reply);
                        return;
                    }
                }
                case XHR, DOWNLOAD -> { transfers.submit(session, entry, id, data, operation == ScriptOperation.DOWNLOAD); return; }
                case ABORT -> transfers.abort(session, scriptId, data);
                case NOTIFICATION -> { showNotification(session, entry, id, data); return; }
                case NOTIFICATION_REMOVE -> {
                    if (notifications != null) notifications.remove(session, scriptId, data.getString("id"));
                }
                case NOTIFICATION_OPEN -> {
                    if (notifications == null) throw new IllegalArgumentException("无效的通知操作");
                    String address = notifications.consumeLink(session, scriptId, data.getString("token"));
                    ScriptBrowser.open(session.contents(), address, true, true, true);
                }
                case CLIPBOARD -> {
                    ScriptBrowser.clipboard(session.contents(), entry.script.name, data.getString("text"), data.getString("mime"));
                }
                case CLOSE_SELF -> ScriptBrowser.close(ScriptBrowser.findTab(session.contents()));
                case FOCUS_SELF -> ScriptBrowser.focus(session.contents());
                case OPEN_TAB -> openTab(session, scriptId, data);
                case CLOSE_TAB -> closeTab(session, scriptId, data, reply);
            }
        } catch (Exception failure) {
            if (!session.incognito()) {
                log.failure(ModuleLog.Source.SCRIPT, scriptId + ":" + op, "GM 操作失败",
                        "操作　" + ModuleLog.scriptName(op) + "\n页面　" + ModuleLog.safeUrl(session.url), failure);
            }
            if ("xhr".equals(op) || "download".equals(op)) {
                transfers.failed(session, scriptId, id);
            }
            if (failure instanceof ScriptCookieQuery.OptionError) reply.put("errorType", "TypeError");
            reply.put("error", failure.getMessage() == null ? "脚本操作失败" : failure.getMessage());
            if ("values".equals(op) && session.sources.containsKey(scriptId)) reply.put("values", store.values(scriptId));
        }
        session.replies.add(reply);
    }

    private void showNotification(Instance session, ScriptStore.Entry entry, String id, JSONObject data) throws Exception {
        String scriptId = entry.id;
        if (notifications == null) notifications = new ScriptNotifications(context, script -> {
            ScriptStore.Entry candidate = store.find(script);
            return candidate != null && candidate.enabled && store.allowed("global")
                    && ScriptOperation.NOTIFICATION.allowed(candidate.script);
        });
        WeakReference<Instance> owner = new WeakReference<>(session);
        notifications.show(session, scriptId, id, entry.script.name, data, session.incognito(), () -> {
            Instance active = owner.get();
            return active != null && engine.authorized(active, scriptId) != null;
        }, (clicked, link) -> {
            Instance active = owner.get();
            if (active == null || active.stopped) return;
            try { engine.enqueueReply(active, new JSONObject().put("id", id).put("result", clicked).put("link", link)); }
            catch (Exception ignored) { }
        });
    }

    private void openTab(Instance session, String scriptId, JSONObject data) throws Exception {
        String handle = data.getString("tab");
        if (handle.length() > 100 || session.tabs.containsKey(handle) || ScriptEngine.documentCount(session, s -> s.tabs.size()) >= 16) {
            throw new IllegalArgumentException("无效的标签页句柄或已达到 16 个标签页上限");
        }
        Object tab = ScriptBrowser.open(session.contents(), data.getString("url"),
                data.getBoolean("active"), data.getBoolean("insert"), data.getBoolean("setParent"));
        session.tabs.put(handle, new OwnedTab(scriptId, tab));
    }

    private static void closeTab(Instance session, String scriptId, JSONObject data, JSONObject reply) throws Exception {
        String handle = data.getString("tab"); OwnedTab tab = session.tabs.get(handle);
        if (tab != null) {
            if (!tab.script.equals(scriptId)) throw new IllegalArgumentException("不能关闭其他脚本的标签页");
            ScriptBrowser.close(tab.tab.get());
            session.tabs.remove(handle);
        }
        reply.put("event", "tabClosed").put("tab", handle);
    }
}
