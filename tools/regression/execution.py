"""Normal installation, with independent top-level page evidence for each script."""
import base64
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import queue
import re
import shlex
import threading
import time
import uuid

from regression.pages import prepare_browser
from regression.plan import ROOT
from regression.runner import Failure, Uncovered

ASSETS = ROOT / 'tools/fixtures/userscripts'
CASES = {
    'normal': ('early_content', 'early_page', 'auto_page', 'body_content', 'body_page',
               'await_content', 'await_page'),
    'capacity': ('storage_capacity',),
    'restore': ('capacity_restore',),
    'frames': ('iframe_same','iframe_cross','iframe_nested','iframe_noframes'),
    'navigation': ('inject','urlchange'),
    'revisit': ('reload',),
    'churn': ('iframe_churn',),
    'tabs': ('tabs_lifecycle',),
    'history': ('bfcache',),
    'cookies': ('cookie_modern', 'cookie_legacy', 'cookie_scope'),
    'downloads': ('download_blob','download_data','download_http','download_abort','download_capacity'),
    'network': ('xhr_json','xhr_capacity','xhr_post','xhr_legacy','xhr_options','xhr_document',
                'xhr_identity','xhr_stream_body','xhr_error','xhr_abort'),
    'storage': ('info','dom','storage', 'storage_numbers', 'batch', 'listener', 'resources', 'grant_isolation'),
    'strict': ('csp_content', 'csp_page', 'csp_auto'),
}


def fixture(name, url):
    kind, realm = name.split('_')
    if name == 'auto_page':
        kind, realm = 'early', 'auto'
    timing = {'body':'body', 'await':'end'}.get(kind, 'start')
    meta = [f'@include {url}', '@noframes', f'@run-at document-{timing}',
            f'@inject-into {realm}', '@grant GM.getValue', '@grant GM.setValue']
    if kind == 'early':
        meta += ['@grant GM.addStyle', '@grant GM.addElement']
    if realm != 'content':
        meta.append('@grant unsafeWindow')
    if kind == 'await':
        dep = (b"var executionOrder=['require-start']; await Promise.resolve(); "
               b"executionOrder.push('require-end'); var dependencyValue=41;")
        meta += ['@top-level-await', '@require data:application/javascript;base64,' + base64.b64encode(dep).decode()]
    js = (ASSETS / (kind+'.js')).read_text().replace('__REALM__',json.dumps(realm))
    js = js.replace('__PAGE__', 'false' if realm == 'content' else 'true')
    report = """const record = ({ok, rooted}) => {
      const data = document.documentElement.dataset;
      const rows = JSON.parse(data.reports || '[]');
      rows.push({id:'CASE',ok, rooted, realm:GM_info.injectInto});
      data.reports = JSON.stringify(rows);
    };""".replace('CASE', name)
    return name, ''.join('// ' + line + '\n' for line in meta) + '// ==/UserScript==\n' + report + '\n' + js


def validate(page, reply, expected):
    if (reply.get('page') != page or reply.get('site') is not True or reply.get('visible') is not True
            or reply.get('csp') is not (page == 'strict')):
        raise Failure('wrong page or CSP control')
    records = reply.get('records', [])
    if Counter(r['id'] for r in records) != Counter(expected):
        raise Failure('missing, repeated or unexpected execution')
    for row in records:
        if row.get('ok') is not True or row.get('realm') != ('content' if page not in ('normal', 'strict') or row['id'].endswith('_content') else 'page'):
            raise Failure('assertion or environment mismatch: ' + row['id'] + ' step ' + str(int(row.get('step',0))))


def run(ctx, page, *, large_downloads=False):
    from test_cold_start import adb
    CHROME = ctx.chrome_package
    prefix = '/' + uuid.uuid4().hex + '/'
    replies = queue.Queue()
    gets = Counter()
    endpoints = Counter()
    documents = {'capacity': (page, 'restore'), 'navigation':(page,'revisit')}.get(page,(page,))
    download_mib = 256 if large_downloads else 33
    site = (ASSETS/'site.js').read_bytes()
    html = (b'<!doctype html><meta charset=utf-8><script src="site.js"></script>'
            b'<script>document.documentElement.dataset.inlineRan="yes"</script>'
            b'<body>Execution test<script src="hold.js"></script><div>Ready</div>')

    class Site(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def end_headers(self):
            self.send_header('Connection','close')
            self.close_connection = True
            super().end_headers()

        def network(self, route):
            endpoints[(self.command,route)] += 1
            n = int(self.headers.get('Content-Length',0))
            if route == 'redirect':
                self.send_response(302)
                self.send_header('Location', prefix + ('json' if page == 'downloads' else 'request-info'))
                self.send_header('Content-Length', '0')
                self.end_headers()
                return
            if route in ('upload-redirect', 'upload-replay'):
                if n != 700003 or self.rfile.read(n) != b'A' * n:
                    return self.send_error(400)
                redirect = route == 'upload-redirect'
                self.send_response(307 if redirect else 200)
                if redirect:
                    self.send_header('Location', prefix + 'upload-replay')
                self.send_header('Content-Length', '0' if redirect else '8')
                self.end_headers()
                if not redirect:
                    self.wfile.write(b'replayed')
                return
            if route == 'upload-limit':
                block = b'\xa5' * (1024 * 1024)
                if n != 16 * len(block) or not all(self.rfile.read(len(block)) == block for _ in range(16)):
                    return self.send_error(400)
                self.send_response(200)
                self.end_headers()
                self.wfile.write(b'ok')
                return
            if route == 'unchanged' and self.headers.get('If-None-Match') == '"rev1"':
                self.send_response(304)
                self.send_header('Content-Length', '5')
                self.end_headers()
                return
            if not 0 <= n <= 2_000_000:
                return self.send_error(413)
            body = self.rfile.read(n)
            content = 'text/plain;charset=utf-8'
            if route == 'json':
                body, content = b'{"ok":true}', 'application/json'
            elif route == 'large-download':
                self.send_response(200)
                self.send_header('Content-Type','application/octet-stream')
                self.send_header('Content-Length',str(download_mib*1024*1024+1))
                self.end_headers()
                block = bytes((i*31+7)&255 for i in range(256))*4096
                for _ in range(download_mib):
                    self.wfile.write(block)
                self.wfile.write(block[:1])
                return
            elif route == 'large-binary':
                body = bytes((i*31+7)&255 for i in range(256))*4096 + bytes((7,38,69))
                content = 'application/octet-stream'
            elif route == 'request-info':
                headers = {k.lower():v for k,v in self.headers.items()
                           if k.lower() in ('user-agent','sec-ch-ua-mobile','sec-ch-ua-platform','sec-ch-ua','cache-control','pragma')}
                body = json.dumps(dict(headers=headers,method=self.command,body=body.decode())).encode()
                content = 'application/json'
            elif route == 'xml':
                body, content = '<root><value>中文</value></root>'.encode(), 'application/xml'
            elif route == 'invalid-json':
                body, content = b'{', 'application/json'
            elif route == 'html':
                body, content = b'<html><body><p>ok</p></body></html>', 'text/html'
            elif route == 'slow':
                time.sleep(2)
            elif route not in ('echo','echo-large'):
                return self.send_error(404)
            self.send_response(200)
            self.send_header('Content-Type',content)
            self.send_header('Content-Length',str(len(body)))
            self.end_headers()
            try:
                self.wfile.write(body)
            except (BrokenPipeError, ConnectionResetError):
                pass

        def do_PATCH(self):
            if self.path == prefix+'echo':
                return self.network('echo')
            self.send_error(404)

        def do_PROPFIND(self):
            if page == 'network' and self.path == prefix+'request-info':
                return self.network('request-info')
            self.send_error(404)

        def do_GET(self):
            if page == 'churn' and self.path.startswith(prefix+'frame?case=churn'):
                endpoints['frame'] += 1
                self.send_response(200)
                self.end_headers()
                return
            if page == 'tabs' and self.path in (prefix+'modern',prefix+'legacy',prefix+'observed'):
                route = self.path[len(prefix):]
                endpoints[route] += 1
                self.send_response(200)
                self.send_header('Cache-Control','no-store')
                self.end_headers()
                if route == 'observed':
                    self.wfile.write(b'modern' if endpoints['modern'] else b'wait')
                else:
                    self.wfile.write(b'<!doctype html><body>Temporary GM tab')
                return
            if (page == 'history' and self.path == prefix+'away') or (page == 'frames'
                    and self.path in [prefix+k for k in ('frames','same','cross','nested')]):
                gets[self.path[len(prefix):]] += 1
                self.send_response(200)
                self.send_header('Content-Type','text/html')
                self.end_headers()
                self.wfile.write((ASSETS/'frame.html').read_bytes() if page == 'frames' else
                                 b'<!doctype html><script>setTimeout(()=>history.back(),350)</script>')
                return
            if self.path not in [prefix+k for k in (*documents,'site.js','hold.js')]:
                if page in ('network','downloads') and self.path.startswith(prefix):
                    return self.network(self.path[len(prefix):])
                return self.send_error(404)
            path = self.path[len(prefix):]
            gets[path] += 1
            if path == 'hold.js':
                time.sleep(.25)
            self.send_response(200)
            if path == 'strict':
                self.send_header('Content-Security-Policy', "script-src 'self'; object-src 'none'")
            self.send_header('Content-Type', 'text/html' if path in documents else 'text/javascript')
            self.send_header('Cache-Control', 'no-cache' if page == 'history' else 'no-store')
            self.end_headers()
            self.wfile.write(html if path in documents else site if path == 'site.js' else b'void 0;')

        def do_POST(self):
            if page == 'network' and self.path.startswith(prefix) and self.path != prefix+'report':
                return self.network(self.path[len(prefix):])
            if self.path != prefix+'report' or not 0 < (n := int(self.headers.get('Content-Length',0))) <= 8192:
                return self.send_error(400)
            payload = json.loads(self.rfile.read(n))
            self.send_response(204)
            self.end_headers()
            replies.put(payload)

    server = ThreadingHTTPServer(('127.0.0.1',0), Site)
    ctx.defer('site', server.server_close)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    ctx.defer('listener', server.shutdown)
    port = adb('reverse','tcp:0','tcp:'+str(server.server_port))
    ctx.defer('reverse',adb,'reverse','--remove','tcp:'+port)
    url = 'http://127.0.0.1:' + port + prefix + page
    urls = [url.removesuffix(page)+key for key in documents]
    if page == 'frames':
        matches = ''.join(f'// @include http://{host}:{port}{prefix}*\n' for host in ('127.0.0.1','localhost'))
        # The first child must not depend on an early script matching the top document.
        children = ''.join(f'// @include http://{host}:{port}{prefix}{path}\n'
                           for host, path in (('127.0.0.1', 'same'), ('localhost', 'cross'), ('127.0.0.1', 'nested')))
        scripts = [('frames', children + (ASSETS/'frames.user.js').read_text()),
                   ('top', matches+'// @noframes\n// @run-at document-end\n// @inject-into content\n// @grant none\n// ==/UserScript==\n'
                    'const d=document.documentElement.dataset; d.topCount=String(Number(d.topCount||0)+1);')]
    elif page not in ('normal','strict'):
        source = (ASSETS/(page+'.user.js')).read_text().replace('__CHECK__',(ASSETS/'check.js').read_text())
        if page == 'downloads':
            source = source.replace('__DOWNLOAD_MIB__', str(download_mib))
        scripts = [(page, ''.join('// @include '+u+'\n' for u in urls) + source)]
    else:
        scripts = [fixture(k,url) for k in CASES[page]]
    if page == 'downloads':
        from regression.download_files import DownloadFiles
        downloads = DownloadFiles(prefix.strip('/'), adb, download_mib)
        downloads.prepare(ctx)
    pid, _, _, query = prepare_browser(ctx, scripts, filtering=False)

    if page == 'tabs':
        urls.extend(url.removesuffix(page)+k for k in ('modern','legacy'))
    if page == 'history':
        urls.append(url.removesuffix(page)+'away')

    def owned():
        return [t['id'] for t in json.loads(query('list')) if t.get('type') == 'page'
                and t.get('url','').split('#',1)[0] in urls and re.fullmatch('[a-zA-Z0-9_-]+', t['id'])]

    def close():
        for target in owned():
            query('close/'+target)
        deadline = time.monotonic() + 5
        while owned():
            if time.monotonic() >= deadline:
                raise Failure('test page not closed')
            time.sleep(.1)

    ctx.defer('execution page',close)
    adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(url),'-p',CHROME)
    if page == 'tabs':
        deadline = time.monotonic()+18
        while time.monotonic() < deadline:
            if endpoints['legacy']:
                children = [t for t in json.loads(query('list')) if t['type']=='page' and t.get('url')==urls[-1]]
                if len(children)==1 and re.fullmatch('[a-zA-Z0-9_-]+',children[0]['id']):
                    query('close/'+children[0]['id'])
                    break
            time.sleep(.12)
        else:
            raise Failure('second GM tab not observed')
        if endpoints['modern']!=1 or endpoints['legacy']!=1:
            raise Failure('wrong child tab GET count')
    origins = set()
    for document in documents:
        try:
            evidence = replies.get(timeout=100)
        except queue.Empty:
            raise Failure('page did not report') from None
        if page == 'history' and evidence.get('missed'):
            raise Uncovered('BFCache not used: document reloaded')
        if evidence['origin'] in origins:
            raise Failure('document not replaced')
        origins.add(evidence['origin'])
        for key in CASES[document]:
            rows = [r for r in evidence['records'] if r.get('id') == key]
            if key in ('early_content', 'early_page', 'auto_page', 'iframe_same', 'iframe_cross', 'iframe_nested') and len(rows) == 1:
                ctx.event('dom-root', legacy=key, rooted=rows[0].get('rooted'))
            ctx.event('execution', legacy=key, count=len(rows), ok=len(rows)==1 and rows[0].get('ok') is True,
                      page_world=len(rows)==1 and rows[0].get('realm')=='page')
        if page in ('network','downloads'):
            rejected = sum(n for (_, route), n in endpoints.items() if route == 'rejected-option')
            ctx.event('rejected-option', count=rejected)
            if rejected:
                raise Failure('invalid request reached HTTP server')
            ctx.event('requests', counts={k+' '+v: n for (k,v),n in endpoints.items()
                      if v in ('redirect','large-download','json','echo','echo-large','request-info','xml','invalid-json','large-binary','slow','missing',
                               'upload-limit','upload-redirect','upload-replay','unchanged','rejected-upload')})
        validate(document, evidence, CASES[document])
    if page == 'network':
        if endpoints['GET','redirect'] != 3 or endpoints['GET','request-info'] != 4:
            raise Failure('unexpected XHR redirect count')
        if any(endpoints['POST', route] != 1 for route in ('upload-redirect', 'upload-replay')):
            raise Failure('unexpected streamed POST replay count')
        if endpoints['POST','upload-limit'] != 1 or endpoints['GET','unchanged'] != 1 or endpoints['POST','rejected-upload']:
            raise Failure('unexpected upload or revalidation request count')
        for method, route in [('GET','json'),('POST','echo-large'),('GET','large-binary'),('POST','echo'),
                              ('GET','request-info'), ('PROPFIND','request-info'), ('PATCH','echo'),
                              ('GET','xml'), ('GET','invalid-json'), ('GET','missing'), ('GET','slow')]:
            if not endpoints[method,route]:
                raise Failure('missing server evidence: ' + route)
    if page == 'downloads':
        downloads.verify(ctx)
        if endpoints != Counter({('GET',route):1 for route in ('large-download','redirect','json','slow')}):
            raise Failure('unexpected download request count')
    expected = Counter(documents) + Counter({'site.js':len(documents), 'hold.js':len(documents)})
    if page == 'frames':
        expected = Counter(('frames','same','cross','nested'))
    if page == 'history':
        expected['away'] = 1
    if page == 'churn':
        ctx.event('churn',requests=endpoints['frame'])
        if not endpoints['frame']:
            raise Failure('no child frame requests')
    if not replies.empty() or gets != expected or len(owned()) != 1:
        raise Failure('missing or duplicated site evidence')
    if adb('shell','pidof','-s',CHROME) != pid:
        raise Failure('Chrome restarted')
