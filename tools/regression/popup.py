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


def validate(rows, gets, opener, gm=False):
    if gets != Counter(('parent', *PAGES)) or set(rows) != {'parent', *PAGES}:
        raise Failure('missing or repeated document GET or report')
    if any(len(values) != 1 for values in rows.values()):
        raise Failure('duplicate page report')
    if rows['parent'][0] != {'ready': True}:
        raise Failure('parent not ready')
    for key in PAGES:
        doc = rows[key][0]
        if (doc['key'] != key or doc['openerPresent'] is not opener or doc['sameOrigin'] is not opener
                or doc['visible'] is not True):
            raise Failure(key + ': wrong document or opener')
        if (not all(math.isfinite(doc[k]) for k in ('origin','dcl','load','done'))
                or not 0 < doc['dcl'] <= doc['load'] <= doc['done'] - 3100):
            raise Failure(key + ': incomplete timing sample')
        if sorted(e['phase'] for e in doc['events']) != ['end', 'idle']:
            raise Failure(key + ': missing or duplicate script')
        if gm:
            replies = doc.get('gm', [])
            if len(replies) != 1 or replies[0] != dict(key=key, storage=True, tab=True, xhr=True):
                raise Failure(key + ': missing, duplicate or invalid GM round trip')
        recovered = opener and key == 'first'
        for event in doc['events']:
            if (event['key'] != key or event['body'] is not True or event['page'] is not (not recovered)
                    or event['state'] not in ('interactive', 'complete')
                    or not doc['dcl'] <= event['ms'] <= doc['done']):
                raise Failure(key + ': unexpected realm, document or timing')
    if rows['first'][0]['origin'] == rows['second'][0]['origin']:
        raise Failure('second navigation reused first document')


def run(ctx, opener, gm=False):
    from test_cold_start import adb, CHROME
    prefix = '/' + uuid.uuid4().hex + '/'
    rows, gets, echoes, changed = {}, Counter(), Counter(), threading.Condition()
    mode = 'opener' if opener else 'noopener'
    child = (ASSETS / 'popup.html').read_bytes()
    parent = '''<!doctype html><meta name=viewport content="width=device-width,initial-scale=1">
    <a id="go" rel="MODE" target="_blank" style="position:fixed;inset:0" href="child/first">Open</a>
    <script>function check(){
      if (document.visibilityState==='visible' && document.hasFocus() &&
          document.elementFromPoint(innerWidth/2,innerHeight/2) === document.querySelector('#go'))
        fetch('result/parent',{method:'POST',body:'{"ready":true}'});
      else setTimeout(check,80);
    } requestAnimationFrame(()=>requestAnimationFrame(check));</script>'''.replace('MODE', mode).encode()
    urls = {prefix+'parent':parent, **{prefix+'child/'+k:child for k in PAGES}}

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
            if not changed.wait_for(lambda: key in rows, 12):
                raise Failure(key + ': missing page report')
            return rows[key][0]

    server = ThreadingHTTPServer(('127.0.0.1',0), Site)
    ctx.defer('server', server.server_close)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    ctx.defer('listener', server.shutdown)
    port = adb('reverse','tcp:0','tcp:'+str(server.server_port))
    ctx.defer('reverse',adb,'reverse','--remove','tcp:'+port)
    base = 'http://127.0.0.1:' + port
    script = '// @include ' + base + prefix + 'child/*\n' + (ASSETS/'popup.user.js').read_text()
    fixtures = [(phase,script.replace('__PHASE__',phase)) for phase in ('end','idle')]
    if gm:
        fixtures.append(('gm', '// @include ' + base + prefix + 'child/*\n' + (ASSETS/'popup-gm.user.js').read_text()))
    pid, width, height, query = prepare_browser(ctx, fixtures)

    def targets():
        return [x['id'] for x in json.loads(query('list')) if x.get('type') == 'page'
                and x.get('url','').removeprefix(base) in urls and x['url'].startswith(base)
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
    adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(base+prefix+'parent'),'-p',CHROME)
    if wait('parent') != {'ready':True}:
        raise Failure('parent link unavailable')
    if (CHROME not in adb('shell','dumpsys activity activities | grep -i resumedactivity | head -4')
            or 'showing=false' not in adb('shell','dumpsys window policy | grep showing=')
            or adb('shell','pidof','-s',CHROME) != pid):
        raise Blocked('Chrome not ready for tap')
    adb('shell','input','tap',str(width//2),str(height//2))
    for key in PAGES:
        doc = wait(key)
        ctx.event('popup', document=key, mode=mode, events=doc['events'], dcl=doc['dcl'],
                  load=doc['load'], gm=doc.get('gm', []))
    if adb('shell','pidof','-s',CHROME) != pid or len(targets()) != 2:
        raise Failure('browser restarted or unexpected popup tab count')
    with changed:
        validate(rows, gets, opener, gm)
        if gm and echoes != Counter(PAGES):
            raise Failure('expected one GM request per document')
