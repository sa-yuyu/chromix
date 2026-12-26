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
            case "page.press":
                return press(args);
            case "page.select":
                return select(args);
            case "page.waitFor":
                return waitFor(args);
            case "page.help":
                return evalJson(args, "JSON.stringify((function(){var d=document.createElement('div');d.textContent='请接管此页面（dsh-go）';d.style='position:fixed;top:0;left:0;right:0;z-index:2147483647;background:#4D6BFE;color:#fff;padding:8px;text-align:center';document.documentElement.appendChild(d);return {ok:true};})())");
            case "page.mark":
            case "page.unmark":
            case "page.bar":
            case "page.ring":
                return new JSONObject().put("ok", true).put("note", "chromix bridge draft: visual fanfare not implemented");
            case "tab.agent":
                agentTarget.set(args.optString("tab", args.optString("tabId", "")));
                return new JSONObject().put("ok", true).put("agentTabId", agentTarget.get());
            case "tab.open":
                return tabOpen(args);
            case "tab.close":
                return tabCommand("Target.closeTarget", args.optString("tabId", ""));
            case "tab.activate":
                return tabCommand("Target.activateTarget", args.optString("tabId", ""));
            case "tab.reload":
                return tabReload(args);
            case "nav.probe":
                return new JSONObject().put("ok", true).put("url", args.optString("url", "")).put("via", "draft-skip");
            case "page.dialog":
                return evalJson(args, "JSON.stringify((function(){window.__bbDialogs=[];window.alert=function(m){window.__bbDialogs.push({type:'alert',message:String(m)});};window.confirm=function(m){window.__bbDialogs.push({type:'confirm',message:String(m)});return true;};window.prompt=function(m,d){window.__bbDialogs.push({type:'prompt',message:String(m)});return d||'';};return {ok:true};})())");
            case "cookies.get":
                return cookiesGet();
            case "net.fetch":
                return netFetch(args);
            case "history.search":
            case "bookmarks.search":
            case "tab.group":
            case "cookies.jar":
                throw new UnsupportedOperationException("not supported on Android Chrome / chromix bridge draft: " + command);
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

    private JSONObject cookiesGet() throws Exception {
        try (CdpClient browser = CdpClient.browser(ignored -> {}, ignored -> {})) {
            String targetId = firstPageTarget(browser);
            JSONObject attached = browser.command("Target.attachToTarget", new JSONObject().put("targetId", targetId).put("flatten", true));
            JSONArray all = browser.command(attached.getString("sessionId"), "Network.getAllCookies", new JSONObject()).getJSONArray("cookies");
            JSONArray out = new JSONArray();
            for (int i = 0; i < all.length(); i++) {
                JSONObject c = all.getJSONObject(i);
                out.put(new JSONObject().put("name", c.optString("name")).put("domain", c.optString("domain"))
                        .put("path", c.optString("path")).put("secure", c.optBoolean("secure"))
                        .put("httpOnly", c.optBoolean("httpOnly")).put("sameSite", c.optString("sameSite"))
                        .put("session", c.optBoolean("session")).put("expirationDate", c.optDouble("expires", -1)));
            }
            return new JSONObject().put("count", out.length()).put("items", out);
        }
    }

    private JSONObject netFetch(JSONObject args) throws Exception {
        String url = JSONObject.quote(args.optString("url", ""));
        String expr = "(async function(){try{var r=await fetch(" + url + ",{credentials:'include'});var t=await r.text();return JSON.stringify({status:r.status,url:r.url,text:t.slice(0,20000)});}catch(e){return JSON.stringify({error:String(e)});}})()";
        return evalJson(args, expr);
    }

    private JSONObject press(JSONObject args) throws Exception {
        String sel = JSONObject.quote(args.optString("selector"));
        String key = JSONObject.quote(args.optString("key", "Enter"));
        String expr = "JSON.stringify((function(){var q=" + sel + ";if(q.indexOf('aria-ref=')===0)q='[data-bb-ref=\\\"'+q.slice(9)+'\\\"]';var e=document.querySelector(q)||document.activeElement;if(!e)return {error:'no element'};var k=" + key + ";e.focus();e.dispatchEvent(new KeyboardEvent('keydown',{key:k,bubbles:true}));e.dispatchEvent(new KeyboardEvent('keyup',{key:k,bubbles:true}));if(k==='Enter'&&e.form&&e.form.requestSubmit)e.form.requestSubmit();return {ok:true,key:k};})())";
        return evalJson(args, expr);
    }

    private JSONObject select(JSONObject args) throws Exception {
        String sel = JSONObject.quote(args.optString("selector"));
        String val = JSONObject.quote(args.optString("value", args.optString("label", "")));
        String expr = "JSON.stringify((function(){var q=" + sel + ";if(q.indexOf('aria-ref=')===0)q='[data-bb-ref=\\\"'+q.slice(9)+'\\\"]';var e=document.querySelector(q);if(!e)return {error:'selector not found'};e.value=" + val + ";e.dispatchEvent(new Event('change',{bubbles:true}));return {ok:true};})())";
        return evalJson(args, expr);
    }

    private JSONObject waitFor(JSONObject args) throws Exception {
        String sel = JSONObject.quote(args.optString("selector"));
        long deadline = System.currentTimeMillis() + Math.min(Math.max(args.optInt("timeoutMs", 5000), 0), 30000);
        while (System.currentTimeMillis() < deadline) {
            JSONObject r = evalJson(args, "JSON.stringify((function(){return {ok:!!document.querySelector(" + sel + ")};})())");
            if (r.optBoolean("ok")) return new JSONObject().put("ok", true).put("matched", true);
            Thread.sleep(200);
        }
        return new JSONObject().put("ok", false).put("timeout", true);
    }

    private JSONObject tabOpen(JSONObject args) throws Exception {
        try (CdpClient browser = CdpClient.browser(ignored -> {}, ignored -> {})) {
            JSONObject reply = browser.command("Target.createTarget", new JSONObject().put("url", args.optString("url", "about:blank")));
            return new JSONObject().put("ok", true).put("tabId", reply.optString("targetId", ""));
        }
    }

    private JSONObject tabCommand(String method, String targetId) throws Exception {
        try (CdpClient browser = CdpClient.browser(ignored -> {}, ignored -> {})) {
            browser.command(method, new JSONObject().put("targetId", targetId));
            return new JSONObject().put("ok", true).put("tabId", targetId);
        }
    }

    private JSONObject tabReload(JSONObject args) throws Exception {
        String targetId = args.optString("tabId", "");
        try (CdpClient browser = CdpClient.browser(ignored -> {}, ignored -> {})) {
            if (targetId.isEmpty()) targetId = firstPageTarget(browser);
            JSONObject attached = browser.command("Target.attachToTarget", new JSONObject().put("targetId", targetId).put("flatten", true));
            browser.command(attached.getString("sessionId"), "Page.reload", new JSONObject());
            return new JSONObject().put("ok", true).put("tabId", targetId);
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
