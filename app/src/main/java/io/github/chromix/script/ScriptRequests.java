// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.content.Context;
import android.content.Intent;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.host.ChromeHost;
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
    private final ScriptTabData tabData = new ScriptTabData();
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
        });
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
            JSONObject data = request.getJSONObject("data");
            if ("cookie".equals(op)) {
                engine.cookieRequest(session, entry, data, reply); return;
            } else if ("values".equals(op)) {
                JSONObject set = data.getJSONObject("set"); JSONArray remove = data.getJSONArray("remove");
                if (set.length() > 0 && !ScriptEngine.grant(entry.script, "GM_setValue", "GM.setValue", "GM_setValues", "GM.setValues")
                        || remove.length() > 0 && !ScriptEngine.grant(entry.script, "GM_deleteValue", "GM.deleteValue", "GM_deleteValues", "GM.deleteValues")) {
                    throw new IllegalArgumentException("未授权的存储操作");
                }
                session.values.write(store, scriptId, set, remove, reply);
                engine.wakeSessionsForValues(scriptId, session);
                if (data.optBoolean("confirm")) {
                    session.earlyHandle.connection.confirmValues(session, reply);
                    return;
                }
            } else if ("xhr".equals(op)) {
                transfers.xhr(session, entry, id, data);
                return;
            } else if ("downloadChunk".equals(op)) {
                transfers.chunk(session, entry, data);
            } else if ("download".equals(op)) {
                transfers.download(session, entry, id, data, reply);
                return;
            } else if ("notification".equals(op)) {
                if (!ScriptEngine.grant(entry.script, "GM_notification", "GM.notification")) throw new IllegalArgumentException("未授权的通知操作");
                if (notifications == null) notifications = new ScriptNotifications(context, script -> {
                    ScriptStore.Entry candidate = store.find(script);
                    return candidate != null && candidate.enabled && store.allowed("global")
                            && ScriptEngine.grant(candidate.script, "GM_notification", "GM.notification");
                });
                notifications.published = engine.notificationObserver;
                WeakReference<Instance> owner = new WeakReference<>(session);
                notifications.show(session, scriptId, id, entry.script.name, data, () -> {
                    Instance active = owner.get();
                    return active != null && engine.authorized(active, scriptId) != null;
                }, (clicked, link) -> {
                    Instance active = owner.get();
                    if (active == null || active.stopped) return;
                    try { engine.enqueueReply(active, new JSONObject().put("id", id).put("result", clicked).put("link", link)); }
                    catch (Exception ignored) { }
                });
                return;
            } else if ("notificationRemove".equals(op)) {
                if (!ScriptEngine.grant(entry.script, "GM_notification", "GM.notification")) throw new IllegalArgumentException("未授权的通知操作");
                if (notifications != null) notifications.remove(session, scriptId, data.getString("id"));
            } else if ("notificationOpen".equals(op)) {
                if (!ScriptEngine.grant(entry.script, "GM_notification", "GM.notification") || notifications == null) throw new IllegalArgumentException("未授权的通知操作");
                String address = notifications.consumeLink(session, scriptId, data.getString("token"));
                ScriptBrowser.open(session.contents(), address, true, true, true);
            } else if ("getTab".equals(op) || "saveTab".equals(op) || "getTabs".equals(op)) {
                if (!ScriptEngine.grant(entry.script, "GM_" + op, "GM." + op)) throw new IllegalArgumentException("未授权的标签页数据操作");
                tabData.prune(ScriptBrowser::closed, idValue -> store.find(idValue) != null);
                if ("getTabs".equals(op)) reply.put("result", tabData.all(scriptId));
                else {
                    Object tab = ScriptBrowser.findTab(session.contents());
                    String tabId = String.valueOf(ChromeHost.tabId(tab));
                    if ("saveTab".equals(op)) tabData.save(tab, tabId, scriptId, data.getJSONObject("value"));
                    else reply.put("result", tabData.get(tab, tabId, scriptId));
                }
            } else if ("clipboard".equals(op)) {
                if (!ScriptEngine.grant(entry.script, "GM_setClipboard", "GM.setClipboard")) throw new IllegalArgumentException("未授权的剪贴板操作");
                ScriptBrowser.clipboard(session.contents(), entry.script.name, data.getString("text"), data.getString("mime"));
                if (engine.clipboardObserver != null) engine.clipboardObserver.accept(scriptId);
            } else if ("closeSelf".equals(op) || "focusSelf".equals(op)) {
                boolean close = "closeSelf".equals(op);
                if (!ScriptEngine.grant(entry.script, close ? "window.close" : "window.focus"))
                    throw new IllegalArgumentException("未授权的当前标签页操作");
                // The target always comes from this authenticated document, never the message.
                Object contents = session.contents();
                if (close) ScriptBrowser.close(ScriptBrowser.findTab(contents));
                else ScriptBrowser.focus(contents);
            } else if ("openTab".equals(op)) {
                if (!ScriptEngine.grant(entry.script, "GM_openInTab", "GM.openInTab")) throw new IllegalArgumentException("未授权的标签页操作");
                String handle = data.getString("tab");
                if (handle.length() > 100 || session.tabs.containsKey(handle) || ScriptEngine.documentCount(session, s -> s.tabs.size()) >= 16) {
                    throw new IllegalArgumentException("无效的标签页句柄或已达到 16 个标签页上限");
                }
                Object tab = ScriptBrowser.open(session.contents(), data.getString("url"),
                        data.getBoolean("active"), data.getBoolean("insert"), data.getBoolean("setParent"));
                session.tabs.put(handle, new OwnedTab(scriptId, tab));
                if (engine.tabObserver != null) engine.tabObserver.accept(scriptId, tab);
            } else if ("closeTab".equals(op)) {
                if (!ScriptEngine.grant(entry.script, "GM_openInTab", "GM.openInTab")) throw new IllegalArgumentException("未授权的标签页操作");
                String handle = data.getString("tab"); OwnedTab tab = session.tabs.get(handle);
                if (tab != null) {
                    if (!tab.script.equals(scriptId)) throw new IllegalArgumentException("不能关闭其他脚本的标签页");
                    ScriptBrowser.close(tab.tab.get());
                    session.tabs.remove(handle);
                }
                reply.put("event", "tabClosed").put("tab", handle);
            } else if ("abort".equals(op)) {
                transfers.abort(session, scriptId, data);
            } else throw new IllegalArgumentException("未知脚本操作");
        } catch (Exception failure) {
            log.failure(ModuleLog.Source.SCRIPT, scriptId + ":" + op, "GM 操作失败",
                    "操作　" + ModuleLog.scriptName(op) + "\n页面　" + ModuleLog.safeUrl(session.url), failure);
            if ("xhr".equals(op) || "download".equals(op)) {
                transfers.failed(session, scriptId, id);
            }
            reply.put("error", failure.getMessage() == null ? "脚本操作失败" : failure.getMessage());
            if ("values".equals(op) && session.sources.containsKey(scriptId)) reply.put("values", store.values(scriptId));
        }
        session.replies.add(reply);
    }
}
