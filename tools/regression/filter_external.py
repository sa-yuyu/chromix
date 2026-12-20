"""Single-use browser probes. Only the public case contacts a non-loopback host."""
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import runpy
import shlex
import threading
import time
import uuid

from regression.actions import script_probe
from regression.pages import prepare_browser
from regression.plan import ROOT
from regression.runner import Failure, Uncovered

WORKER = """
async function request(event) {
  const key = [3,4].includes(event.data) ? event.data : 2;
  const response = await fetch('probe/rewrite?track=1&keep='+key);
  const query = await response.text();
  event.ports[0].postMessage(typeof imports === 'undefined' ? query : {query, imports});
}
"""


def verify(mode, rows, hits, enabled=True):
    if mode in ('reconnect','renew'):
        if len(rows) != 2 or rows[1].get('stage') != 'arestored' or rows[1].get('doc') != rows[0].get('doc'):
            raise Failure('expected the original document after reconnect')
        if rows[1].get('worker') != 'keep=4' or rows[1].get('imports') != [1,0,True]:
            raise Failure('new Shared Worker not filtered after reconnect')
        extra = Counter(['fresh.js','probe/control.js','probe/rewrite?keep=4'])
        if mode == 'reconnect':
            if rows[1].get('surviving') != 'keep=3':
                raise Failure('surviving Shared Worker not filtered after reconnect')
            extra['probe/rewrite?keep=3'] += 1
        if extra - hits:
            raise Failure('missing post-reconnect requests')
        return verify('shared',rows[:1],hits-extra)
    stages = {'history':['afirst','bfirst','aback'], 'restart':['afirst','bfirst'],
              'popup':['afirst','bfirst']}.get(mode, ['afirst'])
    if [r.get('stage') for r in rows] != stages:
        raise Failure('unexpected page sequence')
    expected = Counter()
    documents = {}
    for row, stage in zip(rows, stages):
        role = stage[0]
        if row.get('role') != role or row.get('opener') is not (mode == 'popup' and role == 'b'):
            raise Failure('wrong page or popup opener')
        doc = row.get('doc')
        if not doc or documents.setdefault(role, doc) != doc or len(set(documents.values())) != len(documents):
            raise Failure('document identity changed or reused')
        expected[stage+'/control.js'] += 1
        if not enabled:
            expected[stage+'/blocked.js'] += 1
        if row.get('pair') != [['load',1], ['error',0] if enabled else ['load',1]]:
            raise Failure(stage+' control or block mismatch')
        if mode == 'popup' and role == 'b' and row.get('runs') != [int(enabled)] * 2:
            raise Failure('popup first or repeated scriptlet execution mismatch')
        if row.get('early') is not enabled:
            raise Failure(stage+' first scriptlet mismatch')
    expected.update(documents.keys())
    row = rows[0]
    if mode in ('shared','service'):
        if row.get('worker') == 'unsupported':
            raise Uncovered(mode+' Worker unavailable')
        if mode == 'shared':
            expected['probe/control.js'] += 1
            if not enabled:
                expected['probe/blocked.js'] += 1
            if row.get('imports') != [1, 0 if enabled else 1, enabled]:
                raise Failure('unexpected Shared Worker import result')
        expected[mode+'.js'] += 1
        query = 'keep=2' if enabled else 'track=1&keep=2'
        expected['probe/rewrite?'+query] += 1
        if row.get('worker') != query:
            raise Failure(mode+' Worker query mismatch')
    if mode == 'scriptlets' and row.get('effects') != [enabled,True,enabled]:
        raise Failure('JSON pruning or property read mismatch')
    if mode == 'public' and row.get('external') != [200,'TypeError',200]:
        raise Failure('public resource control or block mismatch')
    if hits != expected:
        raise Failure('unexpected fixture traffic')


def run(ctx, mode, enabled=True):
    import debug_settings as ds
    from test_cold_start import adb, CHROME, stop
    nonce = uuid.uuid4().hex
    prefix = '/'+nonce+'/'+mode+'/'
    code = (ROOT/'tools/fixtures/filter-external.js').read_text()
    hits, rows = Counter(), []
    changed = threading.Condition()
    resume = threading.Event()

    class Site(BaseHTTPRequestHandler):
        protocol_version = 'HTTP/1.1'

        def log_message(self, *args):
            pass

        def reply(self, body, mime='application/javascript'):
            payload = body.encode()
            self.send_response(200)
            self.send_header('Cache-Control','no-cache')
            self.send_header('Content-Type',mime)
            self.send_header('Content-Length',str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def do_GET(self):
            if not self.path.startswith(prefix):
                return self.send_error(404)
            name = self.path[len(prefix):]
            with changed:
                hits[name] += 1
            if name in ('a','b'):
                html = '<!doctype html><meta name="viewport" content="width=device-width"><script>'+code+'</script>'
                if name == 'a' and mode == 'popup':
                    html += '<a style="position:fixed;inset:0" target="_blank" rel="opener" href="b">Open</a>'
                self.reply(html, 'text/html')
            elif re.fullmatch(r'[ab](first|back)/(control|blocked)\.js',name):
                key = name[:-3].replace('/','')
                self.reply(f'window.{key}=(window.{key}||0)+1')
            elif name in ('shared.js','fresh.js'):
                self.reply('''
self.control = self.blocked = 0;
importScripts('probe/control.js');
let rejected = false;
try { importScripts('probe/blocked.js'); } catch (_) { rejected = true; }
const imports = [control,blocked,rejected];
onconnect = e => { e.ports[0].onmessage = request; };
''' + WORKER)
            elif name in ('probe/control.js', 'probe/blocked.js'):
                self.reply('self.'+name[6:-3]+'++')
            elif name == 'service.js':
                self.reply(WORKER+'onmessage=e=>e.waitUntil(request(e));')
            elif re.fullmatch(r'probe/rewrite\?(track=1&)?keep=[234]',name):
                self.reply(name.split('?')[1], 'text/plain')
            else:
                self.send_error(404)

        def do_POST(self):
            size = int(self.headers.get('Content-Length',0))
            if self.path != prefix+'report' or not 0 < size < 1024:
                return self.send_error(400)
            data = json.loads(self.rfile.read(size))
            with changed:
                rows.append(data)
                changed.notify_all()
            if mode in ('reconnect','renew') and data.get('stage') == 'afirst':
                resume.wait(12)
            self.reply('ok','text/plain')

    server = ThreadingHTTPServer(('127.0.0.1',0),Site)
    ctx.defer('server',server.server_close)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    ctx.defer('listener',server.shutdown)
    port = adb('reverse','tcp:0','tcp:'+str(server.server_port))
    ctx.defer('reverse',adb,'reverse','--remove','tcp:'+port)
    root = 'http://127.0.0.1:'+port+prefix
    addresses = [root+'a',root+'b',root.replace('127.0.0.1','localhost')+'b']
    pid,width,height,query = prepare_browser(ctx,[],scripts=False,filtering=enabled,isolated=True)

    def configure():
        receipt = ds.broadcast('filter_fixture',key=f'{nonce}_{port}_normal')
        if ds.wait_applied(receipt,25)['enabled'] is not enabled:
            raise Failure('unexpected filter setting')

    def targets():
        return [x['id'] for x in json.loads(query('list')) if x.get('type') == 'page'
                and x.get('url') in addresses and re.fullmatch('[a-zA-Z0-9_-]+',x['id'])]

    def retire():
        if not adb('shell','pidof -s '+CHROME+' || true'):
            return
        for target in targets():
            query('close/'+target)
        until = time.monotonic()+5
        while targets():
            if time.monotonic() >= until:
                raise Failure('fixture tabs remain')
            time.sleep(.15)

    def launch(role):
        adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(root+role),'-p',CHROME)

    def wait(count):
        with changed:
            changed.wait_for(lambda: len(rows) >= count or any(r.get('failed') for r in rows),35)
            ctx.event('external_filter',mode=mode,enabled=enabled,requests=dict(hits),
                      samples=[{k:r[k] for k in ('stage','early','runs','pair','effects','worker','surviving','imports','external','failed')
                                if k in r} for r in rows])
            if len(rows) != count or any(r.get('failed') for r in rows):
                raise Failure(mode+' missing or failed browser probe')

    configure()
    ctx.defer('owned tabs',retire)
    launch('a')
    if mode in ('reconnect','renew'):
        try:
            wait(1)
            verify('shared',rows,hits)
            if script_probe(adb,CHROME,nonce,port,'shared_drop') != 'dropped':
                raise Failure('shared connection not closed')
            if script_probe(adb,CHROME,nonce,port,'shared_state') != 'restored':
                raise Failure('shared connection not restored on original tab session')
        finally:
            resume.set()
        wait(2)
    elif mode in ('popup','restart'):
        wait(1)
        if len(targets()) != 1:
            raise Failure('missing initial tab')
        if mode == 'popup':
            if CHROME+'/' not in adb('shell','dumpsys activity activities | grep -i resumedactivity | head -4'):
                raise Failure('missing foreground Chrome')
            adb('shell','input','tap',str(width//2),str(height//2))
        else:
            retire()
            stop()
            legacy = runpy.run_path(str(ROOT/'tools/test'))
            legacy['ensure_chrome_debug_receiver'](ctx.adb)
            legacy['wait_hooks_ready'](ctx.adb)
            if ds.broadcast('get',key='adblock.enabled')['enabled'] is not True:
                raise Failure('filter flag lost across restart')
            configure()
            launch('b')
        wait(2)
    else:
        wait(3 if mode == 'history' else 1)
    if len(targets()) != (2 if mode == 'popup' else 1):
        raise Failure('unexpected tab count')
    current = adb('shell','pidof','-s',CHROME)
    if not current.isdigit() or (current != pid) != (mode == 'restart'):
        raise Failure('unexpected browser lifetime')
    if mode == 'public':
        records = script_probe(adb,CHROME,nonce,port,'lists_public')
        ctx.event('public_records', result=records)
        if records != 'blocks:1':
            raise Failure('missing unique public block record')
    with changed:
        verify(mode,rows,hits,enabled)


def live(ctx):
    from test_cold_start import adb, CHROME
    prepare_browser(ctx,[],scripts=False,filtering=False)
    nonce = uuid.uuid4().hex
    state = script_probe(adb,CHROME,nonce,'443','lists_live')
    end = time.monotonic()+50
    while state == 'working' and time.monotonic() < end:
        time.sleep(.3)
        state = script_probe(adb,CHROME,nonce,'443','lists_state')
    ctx.event('live_subscription',state=state)
    if state != 'verified':
        raise Failure('EasyList: '+state)
