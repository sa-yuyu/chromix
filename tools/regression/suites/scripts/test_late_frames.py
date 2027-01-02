"""Single late content script, with no early script to hold the initial navigation."""
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import runpy
import shlex
import threading
import time
import uuid

from regression.pages import prepare_browser
from regression.plan import ROOT, case
from regression.runner import Failure


@case(id='scripts.documents.late_frames', name='Late content in existing and new frames without early scripts',
      tags=['phase2','documents','frames','late_frames','dual_chrome'], requires=['device','chrome','debug'], timeout=100,
      paths=['tools/watch_oopif.mjs','app/src/main/java/io/github/chromix/script/ScriptRegistrations.java',
             'app/src/main/java/io/github/chromix/script/ScriptChildTargets.java',
             'app/src/main/java/io/github/chromix/script/ScriptFrames.java',
             'app/src/main/java/io/github/chromix/script/ScriptEarlyRuntime.java'])
def test_late_frames(ctx):
    from test_cold_start import adb
    CHROME = ctx.chrome_package
    prefix = '/' + uuid.uuid4().hex + '/'
    path = prefix + 'scriptlet-frame'
    kinds = ('same', 'cross', 'nested', 'late')
    seen, requests, reports = Counter(), Counter(), {}
    ready = threading.Event()

    class Site(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def send(self, body, mime='text/html'):
            data = body.encode()
            self.send_response(200)
            self.send_header('Content-Type', mime)
            self.send_header('Cache-Control','no-store')
            self.send_header('Content-Length',str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):
            if not self.path.startswith(prefix):
                return self.send_error(404)
            key = self.path[len(prefix):]
            if key.startswith('gm-') and key[3:] in kinds:
                requests[key[3:]] += 1
                return self.send(key[3:], 'text/plain')
            body = '<!doctype html><body>'
            if key == 'top':
                body += frame('same') + frame('cross')
                body += """<script>
                addEventListener('load', () => setTimeout(() => {
                  const child = document.createElement('iframe');
                  child.src = 'scriptlet-frame?case=late';
                  document.body.append(child);
                }, 1800), {once:true});
                </script>"""
            elif key in ['scriptlet-frame?case='+k for k in kinds]:
                kind = key.split('=')[1]
                seen[kind] += 1
                if kind == 'cross':
                    body += frame('nested')
            else:
                return self.send_error(404)
            self.send(body + """<script>
              addEventListener('load', () => setTimeout(() => {
                const d = document.documentElement.dataset;
                fetch('report', {method:'POST',body:JSON.stringify([
                  new URL(location.href).searchParams.get('case') || 'top',
                  Number(d.runs || 0), Number(d.replies || 0), d.realm || '', d.state || ''
                ])});
              }, 4500), {once:true});
            </script>""")

        def do_POST(self):
            n = int(self.headers.get('Content-Length',0))
            if self.path != prefix+'report' or not 0 < n < 256:
                return self.send_error(400)
            kind, *result = json.loads(self.rfile.read(n))
            if kind in reports:
                reports[kind] = ['duplicate']
            else:
                reports[kind] = result
            self.send('', 'text/plain')
            if len(reports) == 5:
                ready.set()

    server = ThreadingHTTPServer(('127.0.0.1',0), Site)
    ctx.defer('server',server.server_close)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    ctx.defer('listener',server.shutdown)
    port = adb('reverse','tcp:0','tcp:'+str(server.server_port))
    ctx.defer('reverse',adb,'reverse','--remove','tcp:'+port)
    root = 'http://127.0.0.1:'+port+prefix
    other = root.replace('127.0.0.1','localhost')

    def frame(kind):
        base = other if kind == 'cross' else root
        return '<iframe src="'+base+'scriptlet-frame?case='+kind+'"></iframe>'

    source = '// @include '+root+'scriptlet-frame*\n// @include '+other+'scriptlet-frame*\n'+"""// @inject-into content
// @run-at document-end
// @grant GM.xmlHttpRequest
// ==/UserScript==
(async () => {
  const d = document.documentElement.dataset;
  d.runs = Number(d.runs || 0) + 1;
  d.realm = GM_info.injectInto;
  d.state = document.readyState;
  const kind = new URL(location.href).searchParams.get('case');
  const url = new URL('gm-' + kind, location.href).href;
  const response = await GM.xmlHttpRequest({url,anonymous:true,timeout:3000});
  if (response.status === 200 && response.responseText === kind)
    d.replies = Number(d.replies || 0) + 1;
})();"""
    pid, _, _, query = prepare_browser(ctx, [('late content',source)], filtering=False, isolated=True)

    def close():
        def owned():
            return [t for t in json.loads(query('list')) if t.get('url') == root+'top']
        for t in owned():
            if re.fullmatch('[a-zA-Z0-9_-]+', t['id']):
                query('close/'+t['id'])
        for _ in range(40):
            if not owned():
                return
            time.sleep(.1)
        raise Failure('late content test tab remained open')

    ctx.defer('late content tab',close)
    adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(root+'top'),
        '--ez','com.android.browser.create_new_tab','true','-p',CHROME)
    complete = ready.wait(14)
    watch = runpy.run_path(str(ROOT/'tools/test'))['watch_frames']
    with watch(ctx.adb, port=query.port) as watcher:
        nested = watcher.communicate(input=f'{port} {path}\n',timeout=7)[0].strip() == 'nested'
    ctx.event('late_frames', nested=nested, loads=seen, gm=requests, reports=reports)
    if not complete or not nested or seen != Counter(kinds) or adb('shell','pidof','-s',CHROME) != pid:
        raise Failure('missing test document, nested OOPIF or original Chrome process')
    if reports.get('top') != [0,0,'',''] or requests != Counter(kinds) or any(
            reports.get(k) not in ([1,1,'content','interactive'],[1,1,'content','complete']) for k in kinds):
        raise Failure('missing, duplicate or premature content injection or GM response')
