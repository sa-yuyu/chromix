// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.bridge;

import io.github.chromix.core.CdpClient;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Maps dsh-go-browse-use command names onto Chromix's existing CDP channel.
 *
 * <p>Draft: only the read-only core commands are wired here. The remaining
 * command names are accepted by the bridge protocol but answered with a
 * structured "not implemented" error until their CDP translation lands.
 */
public final class BrowserBridgeExecutor implements BrowserBridgeClient.CommandHandler {
    private final AtomicReference<String> agentTarget = new AtomicReference<>("");

    @Override public JSONObject handle(String command, JSONObject args) throws Exception {
        switch (command) {
            case "ping":
                return new JSONObject().put("pong", true).put("sid", "chromix").put("platform", "Android");
            case "tabs.list":
                return tabs();
            case "tab.get":
                return tab(args.optString("tabId", ""));
            case "page.info":
                return evalJson(args, "JSON.stringify((function(){var d=document;return {url:location.href,title:d.title,readyState:d.readyState,lang:d.documentElement.lang||null,charset:d.characterSet,viewport:{w:innerWidth,h:innerHeight,dpr:devicePixelRatio},scroll:{x:scrollX,y:scrollY,maxY:Math.max(0,d.documentElement.scrollHeight-innerHeight)},doc:{w:d.documentElement.scrollWidth,h:d.documentElement.scrollHeight},selection:String(getSelection()||'').slice(0,2000),forms:d.forms.length,links:d.links.length,images:d.images.length};})())");
            case "page.text":
                return evalJson(args, "JSON.stringify((function(){var m=Number(" + args.optInt("max", 20000) + ")||20000;var e=document.querySelector('body');var t=(e?e.innerText:e?e.textContent:'').replace(/[ \\t\\u00a0]+/g,' ').replace(/\\n{3,}/g,'\\n\\n').trim();return {selector:'body',length:t.length,text:t.slice(0,m)};})())");
            case "page.html":
                return evalJson(args, "JSON.stringify({selector:'html',length:document.documentElement.outerHTML.length,html:document.documentElement.outerHTML.slice(0," + args.optInt("max", 60000) + ")})");
            case "page.links":
                return evalJson(args, "JSON.stringify((function(){var out=[];for(var e of document.querySelectorAll('a[href]')){out.push({text:(e.innerText||e.getAttribute('aria-label')||'').replace(/\\s+/g,' ').trim().slice(0,160),href:e.href});if(out.length>=300)break;}return {count:out.length,links:out};})())");
            case "page.eval":
                if (!args.optString("code").isEmpty()) return evalRaw(args, args.optString("code"));
                throw new IllegalArgumentException("code required");
            default:
                throw new UnsupportedOperationException("command not implemented in draft: " + command);
        }
    }

    private JSONObject evalJson(JSONObject args, String expression) throws Exception {
        return new JSONObject(evalRaw(args, expression).getString("value"));
    }

    private JSONObject evalRaw(JSONObject args, String expression) throws Exception {
        String targetId = args.optString("tabId", "");
        try (CdpClient browser = CdpClient.browser(ignored -> {}, ignored -> {})) {
            if (targetId.isEmpty()) targetId = firstPageTarget(browser);
            JSONObject attached = browser.command("Target.attachToTarget",
                    new JSONObject().put("targetId", targetId).put("flatten", true));
            String session = attached.getString("sessionId");
            JSONObject reply = browser.command(session, "Runtime.evaluate",
                    new JSONObject().put("expression", expression).put("returnByValue", true).put("awaitPromise", true));
            if (reply.has("exceptionDetails")) throw new IllegalStateException(reply.getJSONObject("exceptionDetails").toString());
            JSONObject result = reply.getJSONObject("result");
            Object value = result.opt("value");
            if (value instanceof JSONObject) return (JSONObject) value;
            return new JSONObject().put("value", value == null ? "" : String.valueOf(value));
        }
    }

    private JSONObject tabs() throws Exception {
        try (CdpClient browser = CdpClient.browser(ignored -> {}, ignored -> {})) {
            JSONArray infos = browser.command("Target.getTargets", new JSONObject()).getJSONArray("targetInfos");
            JSONArray tabs = new JSONArray();
            int index = 0;
            for (int i = 0; i < infos.length(); i++) {
                JSONObject info = infos.getJSONObject(i);
                if (!"page".equals(info.optString("type"))) continue;
                tabs.put(new JSONObject()
                        .put("id", info.getString("targetId"))
                        .put("index", index++)
                        .put("active", index == 1)
                        .put("title", info.optString("title"))
                        .put("url", info.optString("url"))
                        .put("status", "unknown")
                        .put("agent", info.getString("targetId").equals(agentTarget.get())));
            }
            return new JSONObject().put("count", tabs.length()).put("tabs", tabs).put("agentTabId", agentTarget.get());
        }
    }

    private JSONObject tab(String targetId) throws Exception {
        JSONArray tabs = tabs().getJSONArray("tabs");
        for (int i = 0; i < tabs.length(); i++) if (tabs.getJSONObject(i).getString("id").equals(targetId)) return tabs.getJSONObject(i);
        throw new IllegalArgumentException("unknown tab: " + targetId);
    }

    private static String firstPageTarget(CdpClient browser) throws Exception {
        JSONArray infos = browser.command("Target.getTargets", new JSONObject()).getJSONArray("targetInfos");
        for (int i = 0; i < infos.length(); i++) if ("page".equals(infos.getJSONObject(i).optString("type"))) return infos.getJSONObject(i).getString("targetId");
        throw new IllegalStateException("no page target");
    }
}
