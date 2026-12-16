"""Check ordinary script menus and logs against a DUMP-only Debug receiver."""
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
ROLES = ('main', 'same', 'cross', 'nested')


def validate(gets, rows, expected, logs):
    if gets != Counter(ROLES) or set(rows) != set(ROLES):
        raise Failure('missing or repeated document')
    docs = set()
    for role in ROLES:
        events = rows[role]
        doc = events[0].get('doc') if events else None
        if not isinstance(doc, str) or not doc or doc in docs:
            raise Failure(role + ': invalid document')
        docs.add(doc)
        phases = ['ready', 'called'] if role in expected else ['ready']
        if events != [dict(doc=doc, phase=phase, calls=i, ok=True) for i, phase in enumerate(phases)]:
            raise Failure(role + ': unexpected registration, log result or menu callback')
    if logs != '1:1:1:0':
        raise Failure('GM log mismatch (plain:json:truncated:other) ' + logs)


def script_probe(adb, package, run_id, port, role):
    cmd = ['am', 'broadcast', '-a', 'io.github.chromix.DEBUG_SCRIPT_PROBE', '-p', package,
           '--es', 'run', run_id, '--ei', 'port', port, '--es', 'role', role]
    until = time.monotonic()+6
    while True:
        result = adb('shell', shlex.join(cmd))
        match = re.search(r'Broadcast completed: result=-1, data="([a-z0-9_:]+)"', result)
        if not match:
            raise Failure(role + ': missing Debug receiver result')
        if match[1] != 'pending':
            return match[1]
        if time.monotonic() >= until:
            raise Failure(role + ': session or menu unavailable')
        time.sleep(.15)

def run(ctx):
    from test_cold_start import adb, CHROME
    run_id = uuid.uuid4().hex
    prefix = '/' + run_id + '/'
    html = (ASSETS/'probe.html').read_bytes()
    paths = {prefix + ('probe' if role == 'main' else role): role for role in ROLES}
    changed = threading.Condition()
    gets, rows = Counter(), {}

    class Site(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            if self.path not in paths:
                return self.send_error(404)
            with changed:
                gets[paths[self.path]] += 1
            self.send_response(200)
            self.send_header('Content-Type', 'text/html;charset=utf-8')
            self.send_header('Cache-Control', 'no-store')
            self.end_headers()
            self.wfile.write(html)

        def do_POST(self):
            role = self.path.removeprefix(prefix+'result/')
            if role not in ROLES or self.path != prefix+'result/'+role:
                return self.send_error(404)
            try:
                size = int(self.headers.get('Content-Length', '0'))
                if not 0 < size <= 512:
                    return self.send_error(400)
                data = json.loads(self.rfile.read(size))
                if not isinstance(data, dict):
                    return self.send_error(400)
            except ValueError:
                return self.send_error(400)
            with changed:
                rows.setdefault(role, []).append(data)
                changed.notify_all()
            self.send_response(204)
            self.end_headers()

    server = ThreadingHTTPServer(('127.0.0.1', 0), Site)
    ctx.defer('server', server.server_close)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    ctx.defer('listener', server.shutdown)
    port = adb('reverse', 'tcp:0', 'tcp:'+str(server.server_port))
    ctx.defer('reverse', adb, 'reverse', '--remove', 'tcp:'+port)
    base = 'http://127.0.0.1:' + port + prefix
    url = base + 'probe'
    script = (f'// @include {base}*\n// @include http://localhost:{port}{prefix}*\n'
              + (ASSETS/'probe.user.js').read_text())
    pid, _, _, query = prepare_browser(ctx, [('actions', script)], filtering=False)

    def targets():
        return [x['id'] for x in json.loads(query('list')) if x.get('type') == 'page'
                and x.get('url') == url and re.fullmatch('[a-zA-Z0-9_-]+', x['id'])]

    def retire():
        for target in targets():
            query('close/'+target)
        until = time.monotonic()+6
        while targets():
            if time.monotonic() > until:
                raise Failure('probe tab remains')
            time.sleep(.15)

    def probe(role):
        return script_probe(adb, CHROME, run_id, port, role)

    ctx.defer('owned menu tab', retire)
    adb('shell', 'am', 'start', '-W', '-a', 'android.intent.action.VIEW', '-d', shlex.quote(url), '-p', CHROME)
    with changed:
        if not changed.wait_for(lambda: len(rows) == len(ROLES), 12):
            raise Failure(f'GET {gets} missing registration: ' + ','.join(sorted(set(ROLES)-rows.keys())))
    logs = probe('logs')
    with changed:
        validate(gets, rows, (), logs)
    for i, role in enumerate(ROLES):
        result = probe(role)
        if result != 'sent':
            raise Failure(role + ': ' + result)
        with changed:
            if not changed.wait_for(lambda: any(len(v) > 1 for k,v in rows.items() if k not in ROLES[:i]), 6):
                raise Failure(role + ': missing menu callback')
            validate(gets, rows, ROLES[:i+1], logs)
        ctx.event('menu_callback', role=role, count=1)
    if len(targets()) != 1 or adb('shell', 'pidof', '-s', CHROME) != pid:
        raise Failure('browser restarted or unexpected menu tab count')
    logs = probe('logs')
    with changed:
        validate(gets, rows, ROLES, logs)
    ctx.event('log_counts', counts=logs)
    for key in ('menu', 'iframe_menu', 'gm_log'):
        ctx.event('execution', legacy=key, count=1, ok=True)
