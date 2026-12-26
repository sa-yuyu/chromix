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
            case "page.query":
                return query(args);
            case "page.snapshot":
                return snapshot(args);
            case "page.meta":
                return evalJson(args, "JSON.stringify((function(){var m={};document.querySelectorAll('meta').forEach(function(e){var k=e.getAttribute('name')||e.getAttribute('property')||'';if(k)m[k]=String(e.getAttribute('content')||'').slice(0,500)});return {title:document.title,meta:m,lang:document.documentElement.lang||null};})())");
            case "page.scroll":
                return evalJson(args, "JSON.stringify((function(){var dy=Number(" + args.optInt("dy", 500) + ")||500;scrollBy(0,dy);return {x:scrollX,y:scrollY};})())");
            case "page.scrollTo":
                return evalJson(args, "JSON.stringify((function(){var e=document.querySelector(" + JSONObject.quote(args.optString("selector")) + ");if(!e)return {error:'selector not found'};e.scrollIntoView({block:'center'});return {ok:true};})())");
            case "page.wait":
                Thread.sleep(Math.min(Math.max(args.optInt("ms", 500), 0), 10000));
                return new JSONObject().put("ok", true);
            case "page.click":
                return click(args);
            case "page.fill":
                return fill(args);
            case "extract.emails":
                return evalJson(args, "JSON.stringify((function(){var m=(document.body?document.body.innerText:'').match(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}/g)||[];return {count:m.length,items:Array.from(new Set(m)).slice(0,100)};})())");
            case "extract.phones":
                return evalJson(args, "JSON.stringify((function(){var m=(document.body?document.body.innerText:'').match(/(?:\\+?86[- ]?)?1[3-9]\\d{9}/g)||[];return {count:m.length,items:Array.from(new Set(m)).slice(0,100)};})())");
            case "page.observe":
                JSONObject observed = new JSONObject();
                observed.put("info", evalJson(args, "JSON.stringify((function(){var d=document;return {url:location.href,title:d.title,readyState:d.readyState};})())"));
                observed.put("snapshot", snapshot(args));
                return observed;
            case "nav.goto":
                return navGoto(args);
            case "nav.back":
                return evalJson(args, "JSON.stringify((function(){history.back();return {ok:true,via:'history.back'};})())");
            case "nav.forward":
                return evalJson(args, "JSON.stringify((function(){history.forward();return {ok:true,via:'history.forward'};})())");
            case "screenshot":
                return screenshot(args);
            case "diag.log":
                return new JSONObject().put("total", 0).put("lines", new JSONArray());
            case "diag.clear":
                return new JSONObject().put("ok", true);
            case "page.eval":
                if (!args.optString("code").isEmpty()) return evalRaw(args, args.optString("code"));
                throw new IllegalArgumentException("code required");
            default:
                throw new UnsupportedOperationException("command not implemented in draft: " + command);
        }
    }

    private JSONObject navGoto(JSONObject args) throws Exception {
        String url = args.optString("url", "");
        if (!url.startsWith("http://") && !url.startsWith("https://")) throw new IllegalArgumentException("only http(s)");
        String targetId = args.optString("tabId", "");
        try (CdpClient browser = CdpClient.browser(ignored -> {}, ignored -> {})) {
            if (targetId.isEmpty()) targetId = firstPageTarget(browser);
            JSONObject attached = browser.command("Target.attachToTarget", new JSONObject().put("targetId", targetId).put("flatten", true));
            browser.command(attached.getString("sessionId"), "Page.navigate", new JSONObject().put("url", url));
            return new JSONObject().put("ok", true).put("url", url).put("tabId", targetId);
        }
    }

    private JSONObject screenshot(JSONObject args) throws Exception {
        String targetId = args.optString("tabId", "");
        try (CdpClient browser = CdpClient.browser(ignored -> {}, ignored -> {})) {
            if (targetId.isEmpty()) targetId = firstPageTarget(browser);
            JSONObject attached = browser.command("Target.attachToTarget", new JSONObject().put("targetId", targetId).put("flatten", true));
            JSONObject params = new JSONObject().put("format", args.optString("format", "png"));
            JSONObject shot = browser.command(attached.getString("sessionId"), "Page.captureScreenshot", params);
            String b64 = shot.optString("data", "");
            JSONObject out = new JSONObject().put("tabId", targetId).put("mime", "png").put("bytes", b64.length() * 3 / 4);
            if (args.optBoolean("data") || args.optBoolean("raw")) out.put("base64", b64);
            else out.put("note", "需要图像数据请加 args:{data:true}");
            return out;
        }
    }

    private JSONObject query(JSONObject args) throws Exception {
        String sel = JSONObject.quote(args.optString("selector"));
        String expr = "JSON.stringify((function(){var els=[];try{els=Array.prototype.slice.call(document.querySelectorAll(" + sel + "),0," + args.optInt("max", 50) + ")}catch(e){return JSON.stringify({error:e.message})};var items=els.map(function(e){return {tag:e.tagName.toLowerCase(),id:e.id||null,text:String(e.innerText||e.textContent||'').replace(/\\s+/g,' ').trim().slice(0,200)}});return JSON.stringify({count:items.length,items:items})})())";
        return evalJson(args, expr);
    }

    private JSONObject snapshot(JSONObject args) throws Exception {
        String expr = "JSON.stringify((function(){var sel='a[href],button,input,textarea,select,summary,[role=button],[role=link],[role=tab],[role=checkbox],[role=radio],[role=menuitem],[role=combobox],[role=switch],[role=option],[contenteditable=true],[onclick]';var els=Array.prototype.slice.call(document.querySelectorAll(sel),0,120);var out=[];for(var i=0;i<els.length;i++){var e=els[i];var r=e.getBoundingClientRect();if(r.width<=0||r.height<=0)continue;var ref='e'+(out.length+1);e.setAttribute('data-bb-ref',ref);var n=(e.getAttribute('aria-label')||e.getAttribute('title')||e.innerText||e.textContent||e.getAttribute('placeholder')||'').replace(/\\s+/g,' ').trim().slice(0,120);out.push({ref:ref,role:(e.getAttribute('role')||e.tagName.toLowerCase()),name:n,href:e.href||undefined});}return JSON.stringify({count:out.length,truncated:els.length>120,items:out});})())";
        return evalJson(args, expr);
    }

    private JSONObject click(JSONObject args) throws Exception {
        String sel = JSONObject.quote(args.optString("selector"));
        String expr = "JSON.stringify((function(){var q=" + sel + ";if(q.indexOf('aria-ref=')===0)q='[data-bb-ref=\\\"'+q.slice(9)+'\\\"]';var e=document.querySelector(q);if(!e)return {error:'selector not found'};e.click();return {ok:true};})())";
        return evalJson(args, expr);
    }

    private JSONObject fill(JSONObject args) throws Exception {
        String sel = JSONObject.quote(args.optString("selector"));
        String val = JSONObject.quote(args.optString("value"));
        String expr = "JSON.stringify((function(){var q=" + sel + ";if(q.indexOf('aria-ref=')===0)q='[data-bb-ref=\\\"'+q.slice(9)+'\\\"]';var e=document.querySelector(q);if(!e)return {error:'selector not found'};e.value=" + val + ";e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return {ok:true};})())";
        return evalJson(args, expr);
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
