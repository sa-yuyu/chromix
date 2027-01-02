"""Real Fetch connection, two OOPIF generations, short-lived frames and teardown."""
from collections import Counter
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import runpy
import shlex
import threading
import time
from urllib.parse import urlsplit, parse_qs
import uuid

from regression.actions import script_probe
from regression.pages import prepare_browser
from regression.plan import ROOT
from regression.runner import Blocked, Failure, Uncovered


DOCS = [(0,'top')] + [(n,r) for n in (1,2) for r in ('same','cross','nested')]


def verify_loads(churn, loaded):
    if churn != Counter(range(8)):
        raise Failure('short-lived frame GET mismatch')
    if Counter(loaded) != Counter(range(8)):
        raise Failure('short-lived frame load mismatch')


def verify_cancellations(requests, events):
    if requests != Counter(range(8)):
        raise Failure('cancel frame GET mismatch')
    if Counter(row['i'] for row in events) != Counter(range(8)):
        raise Failure('cancel frame CDP request mismatch')
    for row in events:
        if row.get('outcome') != 'aborted':
            raise Failure(f"frame {row['i']} expected cancellation, got {row.get('outcome','pending')}")


def verify(docs, gets, churn, finish, enabled):
    if set(docs) != set(DOCS) or gets != Counter(DOCS) or len({r['doc'] for r in docs.values()}) != len(DOCS):
        raise Failure('missing, repeated or reused document')
    for key,row in docs.items():
        if (not row['excepted'] or row['early'] is not enabled or
                (row['initial'],row['final']) != (int(enabled),int(enabled))):
            raise Failure(f'{key[0]} {key[1]} early/exception/execution mismatch')
    verify_loads(churn,finish['loaded'])
    if finish['result'] != ('keep=2' if enabled else 'track=1&keep=2'):
        raise Failure('post-churn request mismatch')
    if finish['doc'] != docs[0,'top']['doc'] or finish['final'] != int(enabled):
        raise Failure('top document replaced or scriptlet repeated')


@contextmanager
def verify_release(ctx, retire, state, enabled, pauses):
    """Only defer a fixture assertion after the browser and tab have been verified."""
    first = None
    try:
        yield
    except Failure as error:
        first = error
        ctx.event('lifecycle_error', stage='documents', detail=str(error))

    try:
        retire()
        end = time.monotonic() + 7
        expected = ('released:' if enabled else 'absent:') + str(pauses)
        while (last := state()) != expected:
            if time.monotonic() > end:
                raise Failure('connection not released: ' + last)
            time.sleep(.1)
        ctx.event('released', state=last)
    except Exception as error:
        detail = str(error) if isinstance(error, Failure) else type(error).__name__
        ctx.event('lifecycle_error', stage='release', detail=detail)
        if first is None or isinstance(error, (Blocked, TimeoutError)):
            raise
        raise Failure(f'{first} | release: {detail}') from error
    if first is not None:
        raise first


def verify_bridge(delta, enabled, page_ready):
    if not enabled:
        if delta['pageSeeded'] or delta['pageSkipped']:
            raise Failure('Page restore attempted with filtering off')
        return
    # Two generations of two live OOPIFs. Short-lived targets may detach before registration.
    if delta['inherited'] < 4:
        raise Failure('native inheritance evidence missing')
    if page_ready and (delta['pageSeeded'] < 4 or delta['pageSkipped']):
        raise Failure('incomplete Page restore')


def run(ctx, enabled):
    from test_cold_start import adb
    import debug_settings as ds
    CHROME = ctx.chrome_package
    nonce = uuid.uuid4().hex
    prefix = '/'+nonce+'/'
    source = (ROOT/'tools/fixtures/filter-lifecycle.js').read_text()
    docs, gets, churn, removed, done, errors = {}, Counter(), Counter(), Counter(), [], []
    loads, cancel_gets = [], Counter()
    release = False
    rewrite = []
    changed = threading.Condition()
    gate = 0

    class Site(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def reply(self, text, mime='text/plain'):
            self.send_response(200)
            self.send_header('Content-Type',mime)
            self.send_header('Cache-Control','no-store')
            self.end_headers()
            self.wfile.write(text.encode())

        def do_GET(self):
            url = urlsplit(self.path)
            if not url.path.startswith(prefix):
                return self.send_error(404)
            path = url.path[len(prefix):]
            args = parse_qs(url.query)
            role = args.get('case',[''])[0]
            if path == 'gate':
                return self.reply(str(gate))
            host = 'localhost' if role=='cross' or path in ('churn','cancel') else '127.0.0.1'
            if self.headers.get('Host') != host+':'+port:
                return self.send_error(404)
            with changed:
                if path in ('churn','cancel') and re.fullmatch('i=[0-7]',url.query):
                    index = int(url.query[-1])
                    if path == 'cancel':
                        cancel_gets[index] += 1
                        changed.notify_all()
                        if not changed.wait_for(lambda: release, 35):
                            errors.append('cancel response hold timed out')
                            changed.notify_all()
                        return
                    churn[index] += 1
                    body = ('<!doctype html><script>onload=()=>parent.postMessage('
                            f'{{id:"{nonce}",i:{index}}},"http://127.0.0.1:{port}")</script>')
                    mime = 'text/html'
                elif path == 'top/rewrite':
                    rewrite.append(url.query)
                    body, mime = url.query, 'text/plain'
                else:
                    match = re.fullmatch(r'(?:r([12])/)?scriptlet-frame',path)
                    if not match or (int(match[1] or 0),role) not in DOCS:
                        return self.send_error(404)
                    gets[int(match[1] or 0),role] += 1
                    body, mime = '<!doctype html><script>'+source+'</script><body>', 'text/html'
            self.reply(body,mime)

        def do_POST(self):
            if self.path != prefix+'report' or not 0 < int(self.headers.get('Content-Length',0)) <= 1024:
                return self.send_error(400)
            row = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
            key = row['phase'],row['role']
            host = 'localhost' if row['role']=='cross' else '127.0.0.1'
            with changed:
                if self.headers.get('Host') != host+':'+port:
                    errors.append('wrong origin')
                elif row['kind']=='document' and key in DOCS and key not in docs:
                    docs[key]=row
                elif key == (0,'top') and row['kind']=='removed' and row['doc']==docs[key]['doc']:
                    removed[row['round']]+=1
                elif key == (0,'top') and row['kind']=='loaded' and row['doc']==docs[key]['doc'] and not loads:
                    loads.append(row['loaded'])
                elif key == (0,'top') and row['kind']=='finish':
                    done.append(row)
                else:
                    errors.append('unexpected or repeated result')
                changed.notify_all()
            self.reply('ok')

    def wait(predicate, label):
        with changed:
            if not changed.wait_for(lambda: errors or predicate(), 10):
                raise Failure('missing '+label)
            if errors:
                raise Failure(errors[0])

    def cleanup_evidence():
        owned = [r for r in ctx.cleanups if r['case']==ctx.case.id]
        if enabled and owned and all(r['status']=='pass' for r in owned):
            ctx.event('execution',legacy='cleanup',count=1,ok=True)
    ctx.defer('cleanup evidence',cleanup_evidence)
    server = ThreadingHTTPServer(('127.0.0.1',0),Site)
    def close_server():
        server.server_close()
        if server.fileno() != -1:
            raise Failure('listener remained open')
    ctx.defer('server',close_server)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    ctx.defer('listener',server.shutdown)
    port = adb('reverse','tcp:0','tcp:'+str(server.server_port))
    ctx.defer('reverse',adb,'reverse','--remove','tcp:'+port)
    address = 'http://127.0.0.1:'+port+prefix+'scriptlet-frame?case=top'
    pid,_,_,query = prepare_browser(ctx,[],scripts=False,filtering=enabled,isolated=True)
    receipt = ds.broadcast('filter_fixture',key=f'{nonce}_{port}_normal',package=CHROME)
    if ds.wait_applied(receipt,25,package=CHROME)['enabled'] is not enabled:
        raise Failure('wrong filter configuration')
    tools = runpy.run_path(str(ROOT/'tools/test'))

    def bridge():
        item = ds.broadcast('status',key='hooks.status',package=CHROME)['nativeBridge']
        return item['active'], item['health'], tools['parse_bridge_counters'](item['status']), 'pageRestore=ready' in item['status'].split()

    def state():
        return script_probe(adb,CHROME,nonce,port,'frame_state')

    def tabs():
        return [x['id'] for x in json.loads(query('list')) if x.get('type')=='page' and x.get('url')==address
                and re.fullmatch('[a-zA-Z0-9_-]+',x['id'])]

    def retire():
        for target in tabs():
            query('close/'+target)
        end = time.monotonic()+7
        while tabs():
            if time.monotonic()>end:
                raise Failure('owned tab still present')
            time.sleep(.1)

    active,health,before,page_ready = bridge()
    initial = state()
    if not initial.startswith('absent:'):
        raise Failure('unexpected initial state '+initial)
    pauses = int(initial.split(':')[1])
    fetch = None

    def snapshot(step, expected):
        nonlocal fetch
        end = time.monotonic()+5
        while True:
            raw = state()
            if not enabled and raw == initial:
                break
            if enabled and raw.startswith('live:'):
                _,count,ready,stamp,attached,waiting,failures = raw.split(':')
                if int(count)!=pauses or int(failures):
                    raise Failure('pause or frame error: '+raw)
                if ready=='1' and int(stamp)>0 and int(attached)==expected and waiting=='0':
                    if fetch is not None and stamp!=fetch:
                        raise Failure('Fetch was re-enabled')
                    fetch = stamp
                    break
            if time.monotonic()>end:
                raise Failure(step+' state '+raw)
            time.sleep(.1)
        ctx.event('frame_session',step=step,state=raw)

    ctx.defer('owned frame tab',retire)
    adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(address),'-p',CHROME)
    wait(lambda:(0,'top') in docs,'top')
    snapshot('initial',0)
    gate=1
    for n in (1,2):
        wait(lambda:all((n,r) in docs for r in ('same','cross','nested')),f'round {n}')
        snapshot(f'round_{n}',2)
        with tools['watch_frames'](ctx.adb, port=query.port) as watcher:
            result=watcher.communicate(input=f'{port} {prefix}r{n}/scriptlet-frame\n',timeout=8)[0]
            if watcher.returncode or result.strip()!='nested':
                raise Failure('two live OOPIF targets not observed')
        gate=n*2
        wait(lambda:removed[n]>0,'frame removal')
        snapshot(f'detached_{n}',0)
        gate+=1
    try:
        wait(lambda:loads,'short-lived frame loads')
    finally:
        ctx.event('frame_loads',gets=dict(churn),loaded=loads[0] if loads else [])
    verify_loads(churn,loads[0])
    targets = tabs()
    if len(targets) != 1:
        raise Failure('expected one lifecycle tab')
    events = []
    try:
        with tools['watch_frames'](ctx.adb,'watch_frame_cancellations.mjs',port=query.port) as watcher:
            print(targets[0],port,prefix,file=watcher.stdin,flush=True)
            if watcher.stdout.readline().strip() != 'ready':
                raise Failure('cancel observer unavailable')
            gate = 6
            for batch in range(4):
                pair = (2*batch,2*batch+1)
                wait(lambda:all(cancel_gets[i] for i in pair),f'cancel GETs {pair}')
                gate += 1
            wait(lambda:done,'post-churn request')
            output = watcher.communicate(timeout=6)[0]
            if watcher.returncode:
                raise Failure(f'cancel observer exited {watcher.returncode}')
            events = json.loads(output)
    finally:
        with changed:
            release = True
            changed.notify_all()
            ctx.event('frame_cancellations',gets=dict(cancel_gets),events=events)
    verify_cancellations(cancel_gets,events)
    snapshot('post_churn',0)
    active_now,health_now,after,page_ready_now=bridge()
    delta={k:after[k]-before[k] for k in before}
    ctx.event('lifecycle',active=active,health=health,page_ready=page_ready_now,delta=delta,churn=sum(churn.values()),
              counts=[[docs[key]['initial'],docs[key]['final']] for key in DOCS],
              rewrites=len(rewrite),removed=sum(removed.values()))
    if len(tabs())!=1 or adb('shell','pidof','-s',CHROME)!=pid:
        raise Failure('browser or tab changed')
    with verify_release(ctx, retire, state, enabled, pauses):
        if len(done)!=1 or removed!=Counter([1,2]) or errors or rewrite!=[done[0]['result']]:
            raise Failure('frame teardown or server evidence mismatch')
        verify(docs,gets,churn,dict(done[0],loaded=loads[0]),enabled)
    if enabled and (not active or not active_now or health!='OK' or health_now!='OK'):
        raise Uncovered('native inheritance unavailable')
    if enabled and page_ready != page_ready_now:
        raise Failure('Page restore availability changed')
    verify_bridge(delta, enabled, page_ready)
    if enabled:
        for key in ('connection','native_bridge','web_scriptlet_early','web_scriptlet_frames','web_oopif_churn'):
            ctx.event('execution',legacy=key,count=1,ok=True)
