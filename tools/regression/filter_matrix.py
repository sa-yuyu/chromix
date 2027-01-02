"""Exercise the browser's ordinary filter path with temporary Debug rules."""
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import runpy
import shlex
import threading
import time
from urllib.parse import parse_qs, urlsplit
import uuid

from regression.pages import prepare_browser
from regression.plan import ROOT
from regression.runner import Failure

ROLES = ('top', 'same', 'cross', 'nested')
CHILDREN = {'top': ('same','cross'), 'cross': ('nested',)}


def query_result(query, worker, filtering):
    keep = 'keep=worker' if worker else 'keep=2'
    expected = keep if filtering else ('track=2&' if worker else 'track=1&') + keep
    return {'exact': query == expected, 'track': 'track' in parse_qs(query, keep_blank_values=True)}


def validate(rows, hits, scripts, filtering, degraded=False, frame_workers=False):
    if set(rows) != set(ROLES) or any(len(rows[k]) != 1 for k in ROLES):
        raise Failure('missing or repeated frame report')
    docs = {role: rows[role][0].get('doc') for role in ROLES}
    if len(set(docs.values())) != 4 or not all(docs.values()):
        raise Failure('invalid document identity')
    errors = []
    for role in ROLES:
        row = rows[role][0]
        def check(ok, reason):
            if not ok:
                errors.append(role+':'+reason)
        check(hits[role,'page'] == 1 and row.get('role') == role, 'document')
        check(row.get('childDocs') == {k:docs[k] for k in CHILDREN.get(role,())}, 'ownership')
        check(row.get('initial') == row.get('runs') == int(scripts), 'userscript')
        check(row.get('excepted') is False, 'scriptlet exception')
        check(type(row.get('early')) is bool, 'scriptlet evidence')
        if not degraded or role in ('top','same'):
            check(row.get('early') is filtering, 'early scriptlet')
        check(row.get('elements') == [filtering,filtering,False], 'cosmetic')
        for name in ('control', 'allow', 'blocked'):
            blocked = name == 'blocked' and filtering
            check(hits[role,name] == int(not blocked) and row.get(name) == (
                ['error',0] if blocked else ['load',1]), 'leak' if blocked else name)
        check(row.get('rewrite') == {'exact':True,'track':not filtering}
              and hits[role,'rewrite'] == 1 and hits[role,'track'] == int(not filtering), 'rewrite')
        if frame_workers or role == 'top':
            check(hits[role,'query-worker.js'] == 1 and hits[role,'worker'] == 1 and
                  hits[role,'worker_track'] == int(not filtering) and
                  row.get('worker') == {'exact':True,'track':not filtering}, 'worker rewrite')
    if errors:
        raise Failure(', '.join(errors))


def run(ctx, scripts, filtering, degraded=False, frame_workers=False):
    from test_cold_start import adb
    import debug_settings as ds
    CHROME = ctx.chrome_package
    nonce = uuid.uuid4().hex
    prefix = '/'+nonce+'/'
    path = prefix+'scriptlet-frame'
    source = (ROOT/'tools/fixtures/filter-matrix.js').read_text()
    hits, rows = Counter(), {}
    changed = threading.Condition()

    class Site(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def route(self):
            url = urlsplit(self.path)
            if url.path == path:
                role = parse_qs(url.query).get('case',[''])[0]
                part = 'page'
            else:
                match = re.fullmatch(prefix+r'([a-z]+)/([a-z.\-]+)',url.path)
                if not match:
                    return None
                role,part = match.groups()
            if role not in ROLES or self.headers.get('Host') != ('localhost' if role=='cross' else '127.0.0.1')+':'+port:
                return None
            return role,part,url.query

        def do_GET(self):
            route = self.route()
            if not route:
                return self.send_error(404)
            role,part,query = route
            if part == 'page':
                mime = 'text/html'
                body = (f'<!doctype html><script>{source}</script><body>'
                        f'<div id="static" class="cxStatic{nonce}">static</div>'
                        f'<div id="keep" class="cxKeep{nonce}">control</div>')
            elif part == 'query-worker.js' and (frame_workers or role == 'top'):
                mime = 'application/javascript'
                body = '''self.onmessage = async () => {
                  try {
                    const response = await fetch('rewrite?track=2&keep=worker');
                    self.postMessage(await response.json());
                  } catch (_) { self.postMessage('error'); }
                };'''
            elif part == 'rewrite':
                mime = 'application/json'
                if (frame_workers or role == 'top') and parse_qs(query).get('keep') == ['worker']:
                    part = 'worker'
                result = query_result(query, part == 'worker', filtering)
                body = json.dumps(result)
            elif part in ('control.js','blocked.js','allow.js'):
                part = part[:-3]
                mime = 'application/javascript'
                body = f'window.cx{part}=(window.cx{part}||0)+1;'
            else:
                return self.send_error(404)
            with changed:
                hits[role,part] += 1
                if part == 'worker' and result['track']:
                    hits[role,'worker_track'] += 1
                if part == 'rewrite' and result['track']:
                    hits[role,'track'] += 1
            self.send_response(200)
            self.send_header('Content-Type',mime+';charset=utf-8')
            self.send_header('Cache-Control','no-store')
            self.end_headers()
            self.wfile.write(body.encode())

        def do_POST(self):
            route = self.route()
            if not route or route[1] != 'result':
                return self.send_error(404)
            try:
                length = int(self.headers.get('Content-Length','0'))
                if not 0 < length <= 2048:
                    return self.send_error(400)
                row = json.loads(self.rfile.read(length))
                if not isinstance(row,dict):
                    return self.send_error(400)
            except ValueError:
                return self.send_error(400)
            with changed:
                rows.setdefault(route[0],[]).append(row)
                changed.notify_all()
            self.send_response(204)
            self.end_headers()

    server = ThreadingHTTPServer(('127.0.0.1',0),Site)
    ctx.defer('server',server.server_close)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    ctx.defer('listener',server.shutdown)
    port = adb('reverse','tcp:0','tcp:'+str(server.server_port))
    ctx.defer('reverse',adb,'reverse','--remove','tcp:'+port)
    address = 'http://127.0.0.1:'+port+path+'?case=top'
    if frame_workers:
        address += '&workers=1'
    meta = ''.join(f'// @include http://{host}:{port}{prefix}*\n' for host in ('127.0.0.1','localhost'))
    fixture = meta+'''// @run-at document-start
// @grant unsafeWindow
// ==/UserScript==
unsafeWindow.cxMark=(unsafeWindow.cxMark||0)+1;'''
    pid,_,_,query = prepare_browser(ctx,[('marker',fixture)],scripts,filtering,isolated=True)
    mode = 'degraded' if degraded else 'normal'
    receipt = ds.broadcast('filter_fixture',key=f'{nonce}_{port}_{mode}',package=CHROME)
    status = ds.wait_applied(receipt,25,package=CHROME)
    if status['enabled'] is not filtering:
        raise Failure('filter state differs from requested mode')

    def targets():
        return [x['id'] for x in json.loads(query('list')) if x.get('type')=='page'
                and x.get('url') == address and re.fullmatch('[a-zA-Z0-9_-]+',x['id'])]

    def retire():
        for target in targets():
            query('close/'+target)
        until = time.monotonic()+6
        while targets():
            if time.monotonic() >= until:
                raise Failure('fixture tab remains')
            time.sleep(.15)

    ctx.defer('owned filter tab',retire)
    adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(address),'-p',CHROME)
    with changed:
        changed.wait_for(lambda: len(rows)==4,16)
        for role in ROLES:
            row = rows.get(role,[{}])[0]
            ctx.event('filter_frame',role=role,loads=hits[role,'page'],reports=len(rows.get(role,())),
                      ad_get=hits[role,'blocked'],control_get=hits[role,'control'],early=row.get('early'),
                      allow_get=hits[role,'allow'],rewrite_get=hits[role,'rewrite'],
                      rewrite_ok=row.get('rewrite') == {'exact':True,'track':not filtering},
                      worker_get=hits[role,'worker'],worker_track=hits[role,'worker_track'],
                      worker_ok=row.get('worker') == {'exact':True,'track':not filtering} if frame_workers or role=='top' else None,
                      ad_executions=(row.get('blocked') or [None,None])[1],
                      hidden=row.get('elements'),mark=row.get('initial'),track=hits[role,'track'])
    # Collect after all page reports so log reading cannot delay any fixture requests.
    trace = adb('logcat', '-d', '--pid=' + str(pid), '-v', 'monotonic', '-v', 'usec', '-s', 'ChromixFrame:I', '*:S')
    for line in trace.splitlines():
        match = re.search(r'([0-9]+[.][0-9]+)\]?\s+.*ChromixFrame\s*:\s*(frame=-?[0-9]+ event=[a-z_]+(?: [a-z]+=[A-Za-z0-9_./-]+)*)$', line)
        if match:
            ctx.event('filter_trace', device_us=int(float(match[1]) * 1000000), trace=match[2])
    legacy = runpy.run_path(str(ROOT/'tools/test'))
    with legacy['watch_frames'](ctx.adb, port=query.port if ctx.chrome_version else None) as watcher:
        output = watcher.communicate(input=f'{port} {path}\n',timeout=8)[0]
        if output.strip() != 'nested':
            raise Failure('two live OOPIF targets not confirmed')
    ctx.event('filter_targets',oopif=2,scripts=scripts,filtering=filtering,mode=mode)
    if len(targets()) != 1 or adb('shell','pidof','-s',CHROME) != pid:
        raise Failure('browser restarted or wrong tab')
    with changed:
        validate(rows,hits,scripts,filtering,degraded,frame_workers)
    if filtering and not scripts and not degraded and not frame_workers:
        for key in ('web_frame_network','web_frame_cosmetic','web_rewrite','web_worker_query','web_cosmetic'):
            ctx.event('execution',legacy=key,count=1,ok=True)
