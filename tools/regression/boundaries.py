"""Local-only checks of permission boundaries, CSP and interrupted GM downloads."""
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

DOWNLOAD = ('timeout', 'leave', 'disable', 'revoke')
ASSETS = ROOT / 'tools/fixtures/userscripts'


def validate(kind, counts, rows, disconnected):
    expected = Counter([kind])
    if kind in DOWNLOAD:
        expected['slow'] = 1
        if not disconnected:
            raise Failure('download connection not cancelled')
    if kind == 'csp':
        expected.update(['allowed.js','allowed.css'])
    if kind == 'revoke':
        expected['peer'] = 1
    if counts != expected:
        raise Failure('missing or repeated fixture request')
    if kind in ('leave','disable'):
        if rows:
            raise Failure('unexpected callback report')
        return
    if len(rows) != 1:
        raise Failure('missing or duplicate script report')
    result = rows[0]
    if kind == 'csp' and result.get('inlineStyle') is not False:
        raise Failure('missing or unexpected strict CSP inline style outcome')
    if kind == 'revoke':
        if result != {'peer': ['load', 'end']}:
            raise Failure('unrelated download failed')
    elif kind == 'timeout':
        if result.get('events') != ['timeout','end'] or result.get('settled') is not False:
            raise Failure('bad timeout callback sequence')
    else:
        fields = ('read','write','remove','unchanged','cleaned','control') if kind in ('scope','profile') else (
            'script','style','executed','applied','denied','attached')
        for field in fields:
            if result.get(field) is not True:
                raise Failure(kind+': failed '+field)


def run(ctx, kind):
    from test_cold_start import adb, CHROME
    import debug_settings as settings
    nonce = uuid.uuid4().hex
    prefix = '/'+nonce+'/'
    counts, rows = Counter(), []
    started, dropped, stopping = threading.Event(), threading.Event(), threading.Event()
    changed = threading.Condition()
    peer_started, release_peer = threading.Event(), threading.Event()

    class Site(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            name = self.path.removeprefix(prefix)
            if self.path != prefix+name or name not in (kind,'allowed.js','allowed.css','slow','peer'):
                return self.send_error(404)
            with changed:
                counts[name] += 1
                changed.notify_all()
            self.send_response(200)
            self.send_header('Cache-Control','no-store')
            if name == 'peer':
                self.send_header('Content-Type','application/octet-stream')
                self.send_header('Content-Length','8192')
                self.end_headers()
                self.wfile.write(b'a'*4096)
                peer_started.set()
                if release_peer.wait(15):
                    self.wfile.write(b'b'*4096)
                return
            if name == 'slow':
                self.send_header('Content-Type','application/octet-stream')
                self.send_header('Content-Length',str(1024*1024))
                self.end_headers()
                try:
                    for _ in range(256):
                        self.wfile.write(b'x'*4096)
                        started.set()
                        if stopping.wait(.1):
                            break
                except (BrokenPipeError, ConnectionResetError):
                    dropped.set()
                return
            if name == 'allowed.js':
                self.send_header('Content-Type','text/javascript')
                body = b'document.getElementById("marker").dataset.executed="yes";'
            elif name == 'allowed.css':
                self.send_header('Content-Type','text/css')
                body = b'#marker {color:rgb(12,34,56)}'
            else:
                self.send_header('Content-Type','text/html;charset=utf-8')
                body = b'<!doctype html><title>Boundary fixture</title>'
                if name == 'csp':
                    self.send_header('Content-Security-Policy',"default-src 'self'; script-src 'self'; style-src 'self'")
                    body += (b'<script>document.documentElement.dataset.inline="yes"</script>'
                             b'<style>#marker{font-size:71px}</style><div id="marker">control</div>')
            self.end_headers()
            self.wfile.write(body)

        def do_POST(self):
            if self.path != prefix+'result':
                return self.send_error(404)
            try:
                size = int(self.headers.get('Content-Length','0'))
                if not 0 < size <= 512:
                    return self.send_error(400)
                row = json.loads(self.rfile.read(size))
                if not isinstance(row,dict):
                    return self.send_error(400)
            except ValueError:
                return self.send_error(400)
            with changed:
                rows.append(row)
                changed.notify_all()
            self.send_response(204)
            self.end_headers()

    server = ThreadingHTTPServer(('127.0.0.1',0), Site)
    ctx.defer('server',server.server_close)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    ctx.defer('listener',server.shutdown)
    ctx.defer('stream',stopping.set)
    port = adb('reverse','tcp:0','tcp:'+str(server.server_port))
    ctx.defer('reverse',adb,'reverse','--remove','tcp:'+port)
    base = 'http://127.0.0.1:'+port+prefix
    url = base+kind
    fixture = 'download' if kind in DOWNLOAD else kind
    if kind == 'profile':
        fixture = 'scope'
    include = '// @include '+url+'\n'
    script = include+(ASSETS/('boundary-'+fixture+'.user.js')).read_text()
    fixtures = [(kind,script)]
    if kind == 'revoke':
        ctx.defer('release peer',release_peer.set)
        target = include+'// @description revoke-target\n'+(ASSETS/'boundary-download.user.js').read_text()
        peer = include+(ASSETS/'boundary-peer.user.js').read_text()
        fixtures = [(kind,target),('peer',peer)]
    pid, _, _, query = prepare_browser(ctx, fixtures, filtering=False)

    def targets():
        return [x['id'] for x in json.loads(query('list')) if x.get('type') == 'page'
                and x.get('url') == url and re.fullmatch('[a-zA-Z0-9_-]+',x['id'])]

    def close():
        for target in targets():
            query('close/'+target)
        until = time.monotonic()+5
        while targets():
            if time.monotonic() > until:
                raise Failure('fixture tab remains')
            time.sleep(.15)

    def toggle(enabled):
        settings.broadcast('set',key='userscripts.enabled',value=str(enabled).lower())
        if settings.broadcast('get',key='userscripts.enabled')['enabled'] != enabled:
            raise Failure('userscript toggle not applied')

    def empty():
        return not adb('shell','for f in /sdcard/Download/cx-'+nonce+'-*; do if [ -f "$f" ]; then echo found; fi; done')

    if kind in DOWNLOAD:
        if not empty():
            raise Failure('fixture file already exists')
        ctx.defer('files',adb,'shell','rm -f /sdcard/Download/cx-'+nonce+'-*')
    ctx.defer('owned tab',close)
    adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(url),'-p',CHROME)
    if kind in DOWNLOAD:
        if not started.wait(10) or dropped.is_set():
            raise Failure('no active download before interruption')
        if kind == 'leave':
            if len(targets()) != 1:
                raise Failure('missing download tab')
            close()
        elif kind == 'disable':
            ctx.defer('enable scripts',toggle,True)
            toggle(False)
        elif kind == 'revoke':
            from regression.actions import script_probe
            if not peer_started.wait(6) or dropped.is_set():
                raise Failure('downloads did not overlap')
            if script_probe(adb, CHROME, nonce, port, 'revoke_fixture') != 'disabled':
                raise Failure('single fixture was not disabled')
        if not dropped.wait(9):
            raise Failure('stream still connected')
        if not empty():
            raise Failure('aborted download left a file')
    if kind == 'revoke':
        release_peer.set()
    if kind not in ('leave','disable'):
        with changed:
            if not changed.wait_for(lambda: rows,12):
                raise Failure('fixture did not report')
    if kind == 'revoke':
        import hashlib
        digest = hashlib.sha256(b'a'*4096+b'b'*4096).hexdigest()
        result = adb('shell','sha256sum /sdcard/Download/cx-'+nonce+'-*').split()
        if result != [digest, '/sdcard/Download/cx-'+nonce+'-peer.bin']:
            raise Failure('unexpected surviving file or payload')
    if adb('shell','pidof','-s',CHROME) != pid:
        raise Failure('browser process changed')
    with changed:
        validate(kind,counts,rows,dropped.is_set())
        ctx.event('boundary',scenario=kind,requests=dict(counts),disconnected=dropped.is_set(),
                  inline_style=rows[0].get('inlineStyle') if kind == 'csp' else None)
