"""Local, two-document lifecycle fixtures for the former external checklist."""
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import shlex
import threading
import time
import uuid

from regression.pages import prepare_browser
from regression.plan import ROOT
from regression.runner import Failure

ASSETS = ROOT / 'tools/fixtures/userscripts'
PLAN = {
    'sync': ('reader', 'writer'),
    'value_navigation': ('saved', 'incremented'),
    'restart': ('a', 'b'),
    'cross_history': ('a', 'b', 'back', 'forward'),
    'fallback': ('a', 'b'),
}
REPORT = '''
const role = location.pathname.split('/').pop();
const report = (stage, data) => fetch(new URL('result/'+role, location.href), {
  method:'POST', body:JSON.stringify({stage, doc:performance.timeOrigin, ...data})
});
'''


def validate(kind, loads, rows):
    plan = PLAN[kind]
    if loads != Counter(('a', 'b')) or len(rows) != len(plan):
        raise Failure('document load or report count mismatch')
    if kind == 'sync':
        rows = sorted(rows, key=lambda pair: pair[0])
    docs = {}
    for i, (role, row) in enumerate(rows):
        stage = plan[i]
        if role != 'ab'[i % 2] or row.get('stage') != stage:
            raise Failure(stage+': wrong document or duplicate event')
        doc = row.get('doc')
        if type(doc) not in (int, float) or not 0 < doc < 1e15 or docs.setdefault(role, doc) != doc:
            raise Failure(stage+': document identity mismatch')
        if kind == 'sync':
            first = role == 'a'
            expected = [[None,'ping',first], ['ping','ack',not first]]
            if row.get('value') != ('ping' if first else 'ack') or row.get('changes') != expected:
                raise Failure(stage+': value or remote listener mismatch')
        elif kind == 'value_navigation':
            if role == 'b' and (row.get('first') != 10 or row.get('value') != 10 or row.get('removed') is not False):
                raise Failure('stale GM values on immediate navigation')
            if role == 'b' and (row.get('keys') != ['counter', 'keep', 'moved']
                                or row.get('moved') != '新值' or row.get('keep') != 'stable'):
                raise Failure('incorrect key order or value after deletion and reinsertion')
            if row.get('counter') != 10 + i:
                raise Failure('incorrect GM counter after read-modify-write')
        elif kind == 'fallback':
            if row.get('realm') != ('page' if role == 'a' else 'content') or row.get('ok') is not True:
                raise Failure(stage+': execution realm mismatch')
        else:
            old = (role if i >= 2 else 'none') if kind == 'cross_history' else ('a' if i else 'none')
            if row.get('old') != old or row.get('value') != stage:
                raise Failure(stage+': stale GM value')
            if kind == 'cross_history' and row.get('restored') is not (i >= 2):
                raise Failure(stage+': expected persisted pageshow')
    if len(set(docs.values())) != 2:
        raise Failure('documents not distinct')


def run(ctx, kind, run_at=None, *, broken_dependency=False, realm='content'):
    from test_cold_start import adb, stop
    CHROME = ctx.chrome_package
    prefix = '/'+uuid.uuid4().hex+'/'
    loads, rows, lifecycle = Counter(), [], []
    trace = []
    changed = threading.Condition()
    urls = {}

    class Site(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def role(self, base):
            for role in 'ab':
                if self.path == base+role and 'http://'+self.headers.get('Host','')+prefix+role == urls[role]:
                    return role
            return None

        def do_GET(self):
            role = self.role(prefix)
            if not role:
                return self.send_error(404)
            with changed:
                loads[role] += 1
                changed.notify_all()
            self.send_response(200)
            self.send_header('Content-Type','text/html;charset=utf-8')
            self.send_header('Cache-Control','no-cache')
            self.end_headers()
            self.wfile.write(b'<!doctype html><meta name=viewport content="width=device-width,initial-scale=1">'
                             b'<title>Compatibility</title><script>window.siteMark=39</script>')
            if kind in ('cross_history','restart'):
                self.wfile.write(b'''<script>
                  const nameOfPage = location.pathname.split('/').pop();
                  addEventListener('pageshow', e => {
                    const phase = e.persisted ? 'restored' : 'initial';
                    fetch('show/'+nameOfPage, {method:'POST', body:JSON.stringify({phase})});
                  });
                </script>''')
            if kind == 'fallback' and role == 'a':
                self.wfile.write(b'<a target="_blank" rel="opener" href="b" style="position:fixed;inset:0">Open</a>')

        def do_POST(self):
            shown = self.role(prefix+'show/')
            checkpoint = self.role(prefix+'trace/')
            role = checkpoint or shown or self.role(prefix+'result/')
            if not role:
                return self.send_error(404)
            try:
                size = int(self.headers.get('Content-Length','0'))
                if not 0 < size <= 1024:
                    return self.send_error(400)
                row = json.loads(self.rfile.read(size))
                if not isinstance(row, dict):
                    return self.send_error(400)
            except ValueError:
                return self.send_error(400)
            with changed:
                if checkpoint:
                    phase = row.get('phase')
                    if phase in ('entered','read','written'):
                        trace.append(role+':'+phase)
                elif shown:
                    phase = row.get('phase')
                    lifecycle.append((role, phase == 'restored' if phase in ('initial', 'restored') else None))
                else:
                    rows.append((role, row))
                changed.notify_all()
            self.send_response(204)
            self.end_headers()

    server = ThreadingHTTPServer(('127.0.0.1',0), Site)
    ctx.defer('server', server.server_close)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    ctx.defer('listener', server.shutdown)
    port = adb('reverse','tcp:0','tcp:'+str(server.server_port))
    ctx.defer('reverse',adb,'reverse','--remove','tcp:'+port)
    for role in 'ab':
        host = 'localhost' if kind == 'cross_history' and role == 'b' else '127.0.0.1'
        urls[role] = f'http://{host}:{port}{prefix}{role}'
    meta = ''.join('// @include '+u+'\n' for u in urls.values())
    source = (ASSETS/(kind+'.user.js')).read_text().replace('// ==/UserScript==','// ==/UserScript=='+REPORT)
    if kind == 'value_navigation':
        source = source.replace('__REALM__', realm)
    if run_at:
        source = source.replace('__RUN_AT__', run_at)
    fixtures = [(kind, meta+source)]
    if broken_dependency:
        # Invalid UTF-8 triggers a deterministic @require failure without a network request.
        fixtures.append(('unrelated', '''// @include https://unrelated.example.invalid/*
// @grant none
// @require data:application/javascript;base64,/w==
// ==/UserScript==
void 0;'''))
    pid, width, height, query = prepare_browser(ctx, fixtures, filtering=False)

    def targets():
        return [(x['id'], x['url']) for x in json.loads(query('list')) if x.get('type') == 'page'
                and x.get('url') in urls.values() and re.fullmatch('[a-zA-Z0-9_-]+',x['id'])]

    def retire():
        if not adb('shell','pidof -s '+CHROME+' || true'):
            return
        for target, _ in targets():
            query('close/'+target)
        until = time.monotonic()+5
        while targets():
            if time.monotonic() >= until:
                raise Failure('fixture tab remains')
            time.sleep(.15)

    def launch(role):
        adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(urls[role]),'-p',CHROME)

    def wait(n):
        with changed:
            changed.wait_for(lambda: len(rows) >= n or max(loads.values(),default=0) > 1, 15)
            if len(rows) != n or max(loads.values(),default=0) > 1:
                ctx.event('compatibility_timeout', lifecycle=lifecycle[:5], trace=trace[:8])
                raise Failure(f'{kind}: GET {loads}, reports {len(rows)}/{n}, pageshow {lifecycle[:5]}')

    ctx.defer('owned tabs', retire)
    launch('a')
    if kind == 'restart':
        wait(1)
        retire()
        stop(CHROME)
        if adb('shell','pidof -s '+CHROME+' || true'):
            raise Failure('Chrome did not stop')
        launch('b')
        query.connect(adb('shell','pidof','-s',CHROME))
    elif kind == 'fallback':
        wait(1)
        live = targets()
        foreground = adb('shell','dumpsys activity activities | grep -i resumedactivity || true')
        resumed = set(re.findall(r'(?<!\S)([\w.]+)/', foreground))
        if len(live) != 1 or live[0][1] != urls['a'] or resumed != {CHROME}:
            raise Failure('missing foreground opener')
        adb('shell','input','tap',str(width//2),str(height//2))
    wait(len(PLAN[kind]))
    current = adb('shell','pidof','-s',CHROME)
    if not current.isdigit() or (pid != current) != (kind == 'restart'):
        raise Failure('unexpected Chrome process lifetime')
    live = targets()
    if len(live) != (2 if kind in ('sync','fallback') else 1):
        raise Failure('incorrect number of live tabs')
    if kind in ('cross_history', 'fallback'):
        expected = {urls['b']} if kind == 'cross_history' else set(urls.values())
        if {url for _, url in live} != expected or len({target for target, _ in live}) != len(live):
            raise Failure('unexpected fixture tabs')
    with changed:
        validate(kind, loads, rows)
        evidence = {}
        if kind == 'cross_history':
            if lifecycle != [('a',False),('b',False),('a',True),('b',True)]:
                raise Failure('missing independent pageshow evidence')
            evidence['lifecycle'] = lifecycle
        elif kind == 'fallback':
            evidence['realms'] = [row['realm'] for _, row in rows]
        ctx.event('compatibility', scenario=kind, trace=trace[:8], reports=len(rows), restarted=pid != current,
                  persisted=sum(row.get('restored') is True for _,row in rows), **evidence)
