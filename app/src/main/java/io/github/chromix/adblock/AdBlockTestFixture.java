// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.selftest.SelfTestServer;
import io.github.chromix.selftest.SelfTestServer.Reply;

import java.util.Map;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Read-only HTTP fixtures; only native test code can change phases or readiness. */
public final class AdBlockTestFixture implements SelfTestServer.Routes {
    enum Mode { NORMAL, UPDATED, FAILURE, CYCLE, TRAVERSAL, REDIRECT, DEPTH, HTML }
    @Override public void bind(String root) { this.root = root; }
    public volatile String root;
    volatile Mode mode = Mode.NORMAL;
    public volatile boolean ready;
    final AtomicInteger parent304 = new AtomicInteger();
    private final String pageScript;
    private final Map<String, AtomicInteger> hits = new ConcurrentHashMap<>();
    private final Map<String, String> validators = new ConcurrentHashMap<>();

    public AdBlockTestFixture(String pageScript) { this.pageScript = pageScript; }
    int hits(String route) { AtomicInteger value = hits.get(route); return value == null ? 0 : value.get(); }
    String validator(String route) { return validators.getOrDefault(route, ""); }
    private Reply plain(int code, String body) { return new Reply(code, "text/plain; charset=utf-8", body, ""); }
    @Override public Reply response(String route, String target, Map<String, String> headers) {
        hits.computeIfAbsent(route, ignored -> new AtomicInteger()).incrementAndGet();
        validators.put(route, headers.getOrDefault("if-none-match", ""));
        Mode selected = mode;
        if (route.equals("rules/root.txt")) {
            String etag = "\"parent-v1\"";
            if ((selected == Mode.NORMAL || selected == Mode.UPDATED || selected == Mode.FAILURE)
                    && etag.equals(headers.get("if-none-match"))) {
                parent304.incrementAndGet();
                return new Reply(304, "text/plain", "", "ETag: " + etag + "\r\n");
            }
            String include = switch (selected) {
                case CYCLE -> "root.txt"; case TRAVERSAL -> "../secret.txt";
                case REDIRECT -> "redirect.txt"; case DEPTH -> "depth0.txt"; default -> "child.txt";
            };
            String body = "!#if env_firefox\n!#include inactive.txt\n!#else\n!#include " + include
                    + "\n!#endif\n!#if env_mobile\n" + "127.0.0.1##.ab-static\n"
                    + "127.0.0.1##.ab-dynamic\n"
                    + "127.0.0.1##.ab-keep\n127.0.0.1#@#.ab-keep\n!#endif";
            return new Reply(200, "text/plain; charset=utf-8", body, "ETag: " + etag + "\r\n");
        }
        if (route.equals("rules/child.txt")) {
            if (selected == Mode.FAILURE) return plain(503, "Child unavailable");
            if (selected == Mode.HTML) return new Reply(200, "text/html", "<html>error</html>", "");
            int version = selected == Mode.NORMAL ? 1 : 2;
            String body = "! Child rules\n|" + root + "blocked-v" + version + "$xmlhttprequest\n"
                    + "|" + root + "exception$xmlhttprequest\n@@|" + root + "exception$xmlhttprequest\n"
                    + "|" + root + "rewrite?$removeparam=track\n"
                    + "|" + root + "worker-query?$removeparam=track\n"
                    + "127.0.0.1,localhost##+js(set, __adblockEarly, true)\n"
                    + "127.0.0.1,localhost##+js(set-constant, __adblockExcepted, true)\n"
                    + "127.0.0.1,localhost#@#+js(set-constant, __adblockExcepted, true)\n";
            for (String base : List.of(root, root.replace("://127.0.0.1:", "://localhost:"))) {
                body += "|" + base + "frame-blocked$xmlhttprequest\n"
                        + "|" + base + "frame-exception$xmlhttprequest\n@@|" + base + "frame-exception$xmlhttprequest\n"
                        + "|" + base + "frame-rewrite?$removeparam=track\n";
            }
            body += "127.0.0.1,localhost##.ab-frame-static\n127.0.0.1,localhost##.ab-frame-dynamic\n";
            return new Reply(200, "text/plain; charset=utf-8", body, "ETag: \"child-v" + version + "\"\r\n");
        }
        if (route.equals("rules/redirect.txt"))
            return new Reply(302, "text/plain", "", "Location: " + root + "escape.txt\r\n");
        if (route.startsWith("rules/depth") && route.endsWith(".txt")) {
            try {
                int n = Integer.parseInt(route.substring(11, route.length() - 4));
                return plain(200, "!#include depth" + (n + 1) + ".txt");
            } catch (NumberFormatException invalid) { return plain(404, "Not found"); }
        }
        if (route.equals("churn-frame")) {
            return new Reply(200, "text/html; charset=utf-8", "<!doctype html><html><head><meta charset=utf-8></head>"
                    + "<body><div class=ab-frame-static>churn</div><script>void 0;</script></body></html>", "");
        }
        if (route.equals("filter-frame")) {
            boolean cross = target.contains("case=cross");
            return new Reply(200, "text/html; charset=utf-8", "<!doctype html><html><head><meta charset=utf-8></head><body>"
                    + "<div class=ab-frame-static>广告</div><div class=ab-frame-procedural>sponsor</div><div class=ab-frame-keep>内容</div>"
                    + (cross ? "<iframe src='" + root + "filter-frame?case=nested'></iframe>" : "")
                    + "<script src=frame-filter.js></script></body></html>", "");
        }
        if (route.equals("scriptlet-worker.js")) {
            return new Reply(200, "application/javascript", "postMessage(42);", "");
        }
        if (route.equals("scriptlet-frame")) {
            String kind = target.contains("case=cross") ? "cross" : target.contains("case=nested") ? "nested" : "same";
            return new Reply(200, "text/html; charset=utf-8", "<!doctype html><html><head><meta charset=utf-8>"
                    + "<script>const first={adblockFrame:'" + kind + "',url:location.href,runs:window.__adblockTestRuns,"
                    + "early:window.__adblockEarly===true,excepted:window.__adblockExcepted===undefined,"
                    + "storage:localStorage.getItem('ab-scriptlet-ready')==='true'};"
                    + "addEventListener('load',()=>top.postMessage({...first,finalRuns:window.__adblockTestRuns},'"
                    + java.net.URI.create(root).resolve("/").toString().replaceAll("/$", "") + "'),{once:true});"
                    + "localStorage.removeItem('ab-scriptlet-ready');</script></head><body>"
                    + (kind.equals("cross") ? "<iframe src='" + root + "scriptlet-frame?case=nested'></iframe>" : "")
                    + "</body></html>", "");
        }
        return switch (route) {
            case "page" -> new Reply(200, "text/html; charset=utf-8", "<!doctype html><meta charset=utf-8>"
                    + "<meta name=viewport content='width=device-width,initial-scale=1'><title>广告拦截自动测试</title>"
                    + "<script>window.__adblockFirst={early:window.__adblockEarly===true,"
                    + "excepted:window.__adblockExcepted===undefined,storage:localStorage.getItem('ab-scriptlet-ready')==='true'};</script>"
                    + "<style>body{font:16px sans-serif;padding:24px}#status{white-space:pre-wrap}</style>"
                    + "<h2>广告拦截自动测试</h2><p id=status>正在等待过滤连接…</p>"
                    + "<div class=ab-static>静态测试元素</div><div class=ab-procedural>sponsor</div>"
                    + "<div class=ab-keep>正常内容</div><script src=test.js></script>", "");
            case "test.js" -> new Reply(200, "application/javascript", pageScript, "");
            case "query-worker.js" -> new Reply(200, "application/javascript", """
                    onmessage = async () => {
                      try {
                        const response = await fetch('worker-query?track=1&keep=worker');
                        postMessage(await response.text());
                      } catch (error) {
                        postMessage(String(error));
                      }
                    };
                    """, "");
            case "worker-query" -> plain(200, target.substring(target.indexOf('?') + 1));
            case "state" -> new Reply(200, "application/json", "{\"ready\":" + ready + "}", "");
            case "frame-filter.js" -> new Reply(200, "application/javascript", FRAME_TEST, "");
            case "frame-allowed", "frame-blocked", "frame-exception" -> plain(200, "fixture-ok");
            case "frame-redirect.js" -> new Reply(200, "text/javascript", "window.__frameOriginal=true;", "");
            case "frame-rewrite" -> plain(200, target.substring(target.indexOf('?') + 1));
            case "allowed", "exception", "blocked-v1", "blocked-v2", "scriptlet-fetch" -> plain(200, "fixture-ok");
            case "rewrite" -> plain(200, target.substring(target.indexOf('?') + 1));
            case "redirect.js" -> new Reply(200, "application/javascript", "window.__originalAdScript=true;", "");
            default -> plain(404, "Not found");
        };
    }
    private static final String FRAME_TEST = """
            (async()=>{
              const kind=new URL(location.href).searchParams.get('case'), result={adblockFilterFrame:kind,url:location.href};
              const check=(ok,message)=>{if(!ok)throw Error(message)};
              const run=async(name,fn)=>{try{await fn();result[name]=true}catch(e){result[name]=false;result[name+'Error']=String(e)}};
              const text=async(path)=>{const r=await fetch(path,{cache:'no-store',signal:AbortSignal.timeout(6000)});check(r.ok,'HTTP '+r.status);return r.text()};
              await run('network',async()=>{
                check(await text('frame-allowed?case='+kind)==='fixture-ok','normal request');
                check(await text('frame-exception?case='+kind)==='fixture-ok','exception');
                let blocked=false;try{await text('frame-blocked?case='+kind)}catch(e){blocked=e instanceof TypeError}
                check(blocked,'request not blocked');
                check(await text('frame-rewrite?track=1&keep=2')==='keep=2','query rewrite');
              });
              await run('cosmetics',async()=>{
                const d=document.createElement('div');d.className='ab-frame-dynamic';d.textContent='dynamic';document.body.append(d);
                const hidden=s=>getComputedStyle(document.querySelector(s)).display==='none',until=Date.now()+12000;
                while(!['.ab-frame-static','.ab-frame-dynamic'].every(hidden)){
                  check(Date.now()<until,'frame cosmetics timeout');await new Promise(r=>setTimeout(r,100));}
                check(!hidden('.ab-frame-keep'),'normal content hidden');
              });
              top.postMessage(result,'*');
            })();
            """;
}
