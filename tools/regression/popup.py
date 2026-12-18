"""Top-level popup fixtures: observe the real userscript path without attaching a debugger."""
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import math
import re
import shlex
import threading
import time
import uuid

from regression.pages import prepare_browser
from regression.plan import ROOT
from regression.runner import Blocked, Failure

ASSETS = ROOT / 'tools/fixtures'
PAGES = ('first', 'second')


def validate(rows, gets, opener, gm=False, *, cross=False, sever=False):
    if gets != Counter(('parent', *PAGES)) or set(rows) != {'parent', *PAGES}:
        raise Failure('missing or repeated document GET or report')
    if any(len(values) != 1 for values in rows.values()):
        raise Failure('duplicate page report')
    if rows['parent'][0] != {'ready': True}:
        raise Failure('parent not ready')
    failures = []
    for key in PAGES:
        doc = rows[key][0]
        if (doc['key'] != key or doc['openerPresent'] is not (opener and not sever)
                or doc.get('detached', False) is not (sever and key == 'first')
                or doc['sameOrigin'] is not (opener and not cross and not sever)
                or doc['accessDenied'] is not cross
                or doc['visible'] is not True):
            failures.append(key + ': wrong document or opener')
        if (not all(math.isfinite(doc[k]) for k in ('origin', 'dcl', 'load', 'done'))
                or not 0 < doc['dcl'] <= doc['load'] <= doc['done'] - 3100):
            failures.append(key + ': incomplete timing sample')
        if Counter(e['phase'] for e in doc['events']) != Counter(('end', 'idle')):
            failures.append(key + ': missing or duplicate script')
        if gm:
            replies = doc.get('gm', [])
            if (len(replies) != 1 or replies[0].get('key') != key
                    or any(replies[0].get(k) is not True for k in ('storage', 'batch', 'xhr'))):
                failures.append(key + ': missing, duplicate or invalid GM round trip')
            if len(replies) == 1:
                reply = replies[0]
                if (reply.get('realm') != ('content' if opener else 'page')
                        or reply.get('page') is not (not opener) or reply.get('pageBuiltin') is not (not opener)):
                    failures.append(key + ': unexpected GM execution environment')
        for event in doc['events']:
            label = key + '/' + event['phase'] + ': '
            if event['key'] != key or event['body'] is not True:
                failures.append(label + 'wrong document or missing body')
            isolated = cross or sever
            if event['page'] is not (not isolated) or event.get('realm') != ('content' if isolated else 'page'):
                failures.append(label + ('expected isolated context' if isolated else 'page context unavailable'))
            if event.get('unprivileged') is not True:
                failures.append(label + 'unexpected privileges or missing GM_info')
            if (event['state'] not in ('interactive', 'complete')
                    or not doc['dcl'] <= event['ms'] <= doc['done']):
                failures.append(label + 'wrong execution time')
    if rows['first'][0]['origin'] == rows['second'][0]['origin']:
        failures.append('second navigation reused first document')
    if failures:
        raise Failure('; '.join(failures))


def run(ctx, opener, gm=False, *, cross=False, sever=False, slow=False):
    if sever and (not opener or cross):
        raise ValueError('detachment requires a same-origin opener')
    if cross and not opener:
        raise ValueError('cross-origin access check requires an opener')
    from test_cold_start import adb, CHROME
    prefix = '/' + uuid.uuid4().hex + '/'
    rows, gets, echoes, changed = {}, Counter(), Counter(), threading.Condition()
    mode = 'opener' if opener else 'noopener'
    child = (ASSETS / 'popup.html').read_bytes().replace(b'__SEVER__', b'true' if sever else b'false')
    parent = '''<!doctype html><meta name=viewport content="width=device-width,initial-scale=1">
    <a id="go" rel="MODE" target="_blank" style="position:fixed;inset:0" href="child/first">Open</a>
    <script>function check(){
      if (document.visibilityState==='visible' && document.hasFocus() &&
          document.elementFromPoint(innerWidth/2,innerHeight/2) === document.querySelector('#go'))
        fetch('result/parent',{method:'POST',body:'{"ready":true}'});
      else setTimeout(check,80);
    } requestAnimationFrame(()=>requestAnimationFrame(check));</script>'''.replace('MODE', mode).encode()
    urls = {prefix+'parent':parent, **{prefix+'child/'+k:child for k in PAGES}}

    if slow:
        # Chrome can defer creating the script session until after real DCL. Hold only
        # the page-world readiness signal so both evaluations actually await a promise.
        delay = b"""<script>
        Object.defineProperty(document, 'readyState', {configurable:true, value:'loading'});
        document.addEventListener = function(type, ...args) {
          EventTarget.prototype.addEventListener.call(this,
              type === 'DOMContentLoaded' ? 'fixture-ready' : type, ...args);
        };
        addEventListener('load', () => setTimeout(() => {
          delete document.readyState;
          delete document.addEventListener;
          document.dispatchEvent(new Event('fixture-ready'));
        }, 15000));
        </script>"""
        urls[prefix+'child/first'] = child.replace(b'<script>', delay+b'<script>', 1).replace(b'3200)', b'18000)')

    class Site(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            echo = re.fullmatch(prefix + 'echo/(first|second)', self.path)
            if gm and echo:
                with changed:
                    echoes[echo[1]] += 1
                self.send_response(200)
                self.send_header('Cache-Control', 'no-store')
                self.end_headers()
                self.wfile.write(echo[1].encode())
                return
            if self.path not in urls:
                return self.send_error(404)
            with changed:
                gets[self.path.split('/')[-1]] += 1
            self.send_response(200)
            self.send_header('Content-Type', 'text/html;charset=utf-8')
            self.send_header('Cache-Control', 'no-store')
            self.end_headers()
            self.wfile.write(urls[self.path])

        def do_POST(self):
            match = re.fullmatch(prefix+'result/(parent|first|second)', self.path)
            if not match or not 0 < (size := int(self.headers.get('Content-Length', '0'))) <= 8192:
                return self.send_error(400)
            data = json.loads(self.rfile.read(size))
            self.send_response(204)
            self.end_headers()
            with changed:
                rows.setdefault(match[1], []).append(data)
                changed.notify_all()

    def wait(key):
        with changed:
            if not changed.wait_for(lambda: key in rows, 28 if slow and key == 'first' else 12):
                raise Failure(key + ': missing page report')
            return rows[key][0]

    server = ThreadingHTTPServer(('127.0.0.1',0), Site)
    ctx.defer('server', server.server_close)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    ctx.defer('listener', server.shutdown)
    port = adb('reverse','tcp:0','tcp:'+str(server.server_port))
    ctx.defer('reverse',adb,'reverse','--remove','tcp:'+port)
    base = 'http://127.0.0.1:' + port
    parent_base = base
    if cross:
        parent_port = adb('reverse', 'tcp:0', 'tcp:' + str(server.server_port))
        if parent_port == port:
            raise Failure('distinct parent and child ports required')
        ctx.defer('parent reverse', adb, 'reverse', '--remove', 'tcp:' + parent_port)
        parent_base = 'http://127.0.0.1:' + parent_port
        urls[prefix+'parent'] = parent.replace(b'child/first', (base + prefix + 'child/first').encode())
    owned = {parent_base + prefix + 'parent', *(base + prefix + 'child/' + k for k in PAGES)}
    script = '// @include ' + base + prefix + 'child/*\n' + (ASSETS/'popup.user.js').read_text()
    fixtures = [(phase,script.replace('__PHASE__',phase)) for phase in ('end','idle')]
    if gm:
        fixtures.append(('gm', '// @include ' + base + prefix + 'child/*\n' + (ASSETS/'popup-gm.user.js').read_text()))
    pid, width, height, query = prepare_browser(ctx, fixtures)

    def targets():
        return [x['id'] for x in json.loads(query('list')) if x.get('type') == 'page'
                and x.get('url') in owned
                and re.fullmatch('[a-zA-Z0-9_-]+',x['id'])]

    def retire():
        for target in targets():
            query('close/'+target)
        until = time.monotonic()+6
        while targets():
            if time.monotonic() > until:
                raise Failure('popup tabs remain')
            time.sleep(.15)

    ctx.defer('owned popup tabs', retire)
    adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(parent_base+prefix+'parent'),'-p',CHROME)
    if wait('parent') != {'ready':True}:
        raise Failure('parent link unavailable')
    if (CHROME not in adb('shell','dumpsys activity activities | grep -i resumedactivity | head -4')
            or 'showing=false' not in adb('shell','dumpsys window policy | grep showing=')
            or adb('shell','pidof','-s',CHROME) != pid):
        raise Blocked('Chrome not ready for tap')
    adb('shell','input','tap',str(width//2),str(height//2))
    if slow:
        from regression.actions import script_probe

        def root_connection():
            state = script_probe(adb, CHROME, prefix[1:-1], port, 'popup_state').split(':')
            if len(state) != 2 or not state[0].isdigit() or int(state[0]) == 0:
                raise Failure('popup root connection unavailable')
            ctx.event('root', sent=int(state[1]))
            if state[1] != '2':
                raise Failure('expected two pending popup injections')
            return state[0]

        time.sleep(2)
        before = root_connection()
        time.sleep(11)
        if root_connection() != before:
            raise Failure('popup replaced its root connection while waiting for DOMContentLoaded')
    for key in PAGES:
        doc = wait(key)
        if slow and key == 'first' and any(e['ms'] < 15000 for e in doc['events']):
            raise Failure('popup did not exceed the evaluation timeout')
        ctx.event('popup', document=key, mode=mode, events=doc['events'], dcl=doc['dcl'],
                  load=doc['load'], gm=doc.get('gm', []), opener=doc['openerPresent'],
                  same_origin=doc['sameOrigin'], access_denied=doc['accessDenied'], detached=doc['detached'])
    if adb('shell','pidof','-s',CHROME) != pid or len(targets()) != 2:
        raise Failure('browser restarted or unexpected popup tab count')
    with changed:
        validate(rows, gets, opener, gm, cross=cross, sever=sever)
        if gm and echoes != Counter(PAGES):
            raise Failure('expected one GM request per document')
