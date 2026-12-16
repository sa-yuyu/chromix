"""PC-controlled subscription responses and independent browser request evidence."""
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import shlex
import threading
import time
from urllib.parse import urlsplit
import uuid

from regression.actions import script_probe
from regression.pages import prepare_browser
from regression.runner import Failure

ROLES = ('top','same','cross','nested')
LEGACY = ('includes','origins','update','rollback','paths','offline','core')


def verify_lists(trace):
    paths = Counter(name for name, _, _ in trace)
    required = {'root.txt': 8, 'child.txt': 4, 'redirect.txt': 1,
                **{f'depth{i}.txt':1 for i in range(8)}}
    if paths != required:
        raise Failure('unexpected subscription requests: roots=%d children=%d depth=%d total=%d' % (
            paths['root.txt'],paths['child.txt'],sum(paths[f'depth{i}.txt'] for i in range(9)),len(trace)))
    expected = ['root.txt','child.txt']*4 + ['root.txt']*3 + ['redirect.txt','root.txt']
    expected += [f'depth{i}.txt' for i in range(8)]
    if [name for name, _, _ in trace] != expected or trace[11][2] != 302:
        raise Failure('unexpected include order or redirect')
    parent = [(etag,status) for name,etag,status in trace if name=='root.txt']
    child = [(etag,status) for name,etag,status in trace if name=='child.txt']
    if parent != [('',200),('"parent-v1"',304),('"parent-v1"',304)] + [('"parent-v1"',200)]*5:
        raise Failure('parent validator or 304 mismatch')
    if child != [('',200),('"child-v1"',200),('"child-v2"',503),('"child-v2"',200)]:
        raise Failure('child validator or rollback mismatch')


def verify_records(hits, records):
    expected = Counter((role,part) for role in ROLES for part in ('page','allowed','exception','blocked'))
    expected['top','blocked-v1'] = 1
    if hits != expected:
        raise Failure('incomplete control requests, repeated frames or ad reached server')
    if records != '4:4:4:1:2:1:4:4:4':
        raise Failure('tab/page/entries/top/same/cross/rule/title/child mismatch: '+records)


class Fixture:
    def __init__(self, nonce):
        self.prefix = '/'+nonce+'/'
        self.trace = []
        self.hits = Counter()
        self.changed = threading.Condition()

    def rules(self, name, validator):
        step = sum(row[0]=='root.txt' for row in self.trace) + int(name=='root.txt')
        status, body, headers = 200, '', {}
        if name=='root.txt':
            headers['ETag']='"parent-v1"'
            if step in (2,3) and validator == headers['ETag']:
                status = 304
            child = {5:'root.txt',6:'../secret.txt',7:'redirect.txt',8:'depth0.txt'}.get(step,'child.txt')
            body = '!#if env_firefox\n!#include inactive.txt\n!#else\n!#include '+child+'\n!#endif\n'
        elif name=='child.txt':
            if step==3:
                status,body = 503,'Unavailable'
            elif step==4:
                headers['Content-Type']='text/html'
                body='<html>Error</html>'
            else:
                version = 1 if step==1 else 2
                headers['ETag']=f'"child-v{version}"'
                body = f'! child\n|{self.root}blocked-v{version}$xmlhttprequest\n'
                for root in (self.root,self.root.replace('127.0.0.1','localhost')):
                    body+=f'|{root}frame-blocked$xmlhttprequest\n|{root}exception$xmlhttprequest\n@@|{root}exception$xmlhttprequest\n'
        elif name=='redirect.txt':
            status,headers['Location']=302,self.root+'escape.txt'
        elif re.fullmatch(r'depth[0-7]\.txt',name):
            body=f'!#include depth{int(name[5])+1}.txt\n'
        else:
            status=404
        self.trace.append((name,validator,status))
        return status,'' if status==304 else body,headers

    def page(self, role):
        block = 'blocked-v2' if role=='top' else 'frame-blocked'
        html = '''<!doctype html><body><script>
        (async () => {
          const get = async part => {
            const r = await fetch(part+'?case=ROLE',{cache:'no-store',signal:AbortSignal.timeout(6000)});
            if (!r.ok) throw new Error('HTTP '+r.status);
            return r.text();
          };
          if (await get('allowed') !== 'ok' || await get('exception') !== 'ok') return;
          let blocked = false;
          try { await get('BLOCK'); } catch (e) { blocked = e instanceof TypeError; }
          if ('ROLE' === 'top' && await get('blocked-v1') !== 'ok') return;
          await fetch('report?case=ROLE',{method:'POST',body:blocked?'blocked':'leaked'});
        })();</script>'''.replace('ROLE',role).replace('BLOCK',block)
        for child in {'top':('same','cross'),'cross':('nested',)}.get(role,()):
            root = self.root.replace('127.0.0.1','localhost') if child=='cross' else self.root
            html+=f'<iframe src="{root}{child}"></iframe>'
        return html

    def handler(self):
        fixture = self
        class Site(BaseHTTPRequestHandler):
            def log_message(self,*args):
                pass

            def reply(self,status,body,headers):
                self.send_response(status)
                self.send_header('Content-Type',headers.pop('Content-Type','text/plain'))
                self.send_header('Cache-Control','no-store')
                for name,value in headers.items():
                    self.send_header(name,value)
                self.end_headers()
                self.wfile.write(body.encode())

            def do_GET(self):
                url=urlsplit(self.path)
                if not url.path.startswith(fixture.prefix):
                    return self.send_error(404)
                name=url.path[len(fixture.prefix):]
                with fixture.changed:
                    if name.startswith('rules/') or name in ('escape.txt','secret.txt'):
                        response=fixture.rules(name.removeprefix('rules/'),self.headers.get('If-None-Match',''))
                    else:
                        role='top' if name=='page' else name if name in ROLES else url.query.removeprefix('case=')
                        host='localhost' if role=='cross' else '127.0.0.1'
                        if role not in ROLES or self.headers.get('Host')!=host+':'+fixture.port:
                            return self.send_error(404)
                        if name in ('page','same','cross','nested'):
                            fixture.hits[role,'page']+=1
                            response=200,fixture.page(role),{'Content-Type':'text/html'}
                        elif name in ('allowed','exception','blocked-v1','blocked-v2','frame-blocked'):
                            fixture.hits[role,name]+=1
                            response=200,'ok',{}
                        else:
                            return self.send_error(404)
                self.reply(*response)

            def do_POST(self):
                role=self.path.removeprefix(fixture.prefix+'report?case=')
                host='localhost' if role=='cross' else '127.0.0.1'
                if (role not in ROLES or self.headers.get('Host')!=host+':'+fixture.port
                        or self.headers.get('Content-Length') not in ('6','7')):
                    return self.send_error(400)
                part='blocked' if self.rfile.read(int(self.headers['Content-Length']))==b'blocked' else 'leaked'
                with fixture.changed:
                    fixture.hits[role,part]+=1
                    fixture.changed.notify_all()
                self.reply(200,'ok',{})
        return Site


def run(ctx):
    from test_cold_start import adb, CHROME
    import debug_settings as ds
    nonce=uuid.uuid4().hex
    f=Fixture(nonce)
    server=ThreadingHTTPServer(('127.0.0.1',0),f.handler())
    ctx.defer('subscription server',server.server_close)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    ctx.defer('subscription listener',server.shutdown)
    f.port=adb('reverse','tcp:0','tcp:'+str(server.server_port))
    ctx.defer('subscription reverse',adb,'reverse','--remove','tcp:'+f.port)
    f.root='http://127.0.0.1:'+f.port+f.prefix
    pid,_,_,query=prepare_browser(ctx,[],scripts=False,filtering=True,isolated=True)
    def probe(role):
        return script_probe(adb,CHROME,nonce,f.port,'lists_'+role)
    receipt=ds.broadcast('status')
    state=probe('start')
    deadline=time.monotonic()+50
    while state=='working' and time.monotonic()<deadline:
        time.sleep(.15)
        state=probe('state')
    ctx.event('subscription',state=state,requests=len(f.trace),responses=[r[2] for r in f.trace])
    if not state.startswith('loaded:'):
        raise Failure('subscription stage: '+state)
    verify_lists(f.trace)
    for key in LEGACY:
        ctx.event('execution',legacy=key,count=1,ok=True)
    ds.wait_applied(dict(instance=receipt['instance'],generation=int(state.split(':')[1]),enabled=True),25)
    address=f.root+'page'
    def owned():
        return [x['id'] for x in json.loads(query('list')) if x.get('type')=='page'
                and x.get('url')==address and re.fullmatch('[a-zA-Z0-9_-]+',x['id'])]
    def retire():
        for target in owned():
            query('close/'+target)
        end=time.monotonic()+6
        while owned():
            if time.monotonic()>=end:
                raise Failure('subscription tab remains')
            time.sleep(.1)
    ctx.defer('subscription tab',retire)
    adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(address),'-p',CHROME)
    with f.changed:
        f.changed.wait_for(lambda:sum(f.hits[r,k] for r in ROLES for k in ('blocked','leaked'))>=4,12)
    records=probe('records')
    ctx.event('subscription_records',counts=records,frames=[f.hits[r,'page'] for r in ROLES],
              removed_get=f.hits['top','blocked-v1'],blocked_get=f.hits['top','blocked-v2'],
              exceptions=[f.hits[r,'exception'] for r in ROLES],
              frame_blocked_get=[f.hits[r,'frame-blocked'] for r in ROLES[1:]],
              blocked=[f.hits[r,'blocked'] for r in ROLES],controls=[f.hits[r,'allowed'] for r in ROLES])
    if len(owned())!=1 or adb('shell','pidof','-s',CHROME)!=pid:
        raise Failure('subscription page ownership changed')
    verify_lists(f.trace)
    verify_records(f.hits,records)
    for key in ('records','web_allow','web_block'):
        ctx.event('execution',legacy=key,count=1,ok=True)
