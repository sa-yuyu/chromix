"""Cross-check GM callbacks with Android state before advancing the fixture."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from queue import Empty, Queue
import re
import shlex
import threading
import time
import uuid

from regression.actions import script_probe
from regression.pages import prepare_browser
from regression.plan import ROOT
from regression.runner import Blocked, Failure

# stage -> cumulative event count, active Android notification (None for clipboard)
STEPS = {
    'begin': (0, None), 'text': (1, None), 'html': (2, None),
    'first': (2, 'first'), 'second': (3, 'second'), 'retained': (3, 'second'),
    'removed': (4, 'empty'), 'timeout': (4, 'timeout'), 'expired': (5, 'empty'),
    'click': (5, 'click'), 'clicked': (7, 'empty'), 'leave': (7, 'leave'), 'reloaded': (0, 'empty')
}
CALLS = ['text', 'html', 'first', 'second', 'timeout', 'clicked', 'click']
IDS = ('clipboard', 'notifications', 'notification_click', 'notification_leave')


def validate(stage, row, loads, original):
    count, _ = STEPS[stage]
    if not isinstance(row, dict) or row.get('name') != stage or row.get('events') != CALLS[:count]:
        raise Failure(stage + ': unexpected step or callback sequence')
    doc = row.get('doc')
    if type(doc) not in (int, float) or not 0 < doc < 1e15:
        raise Failure(stage + ': missing document identity')
    reload = stage == 'reloaded'
    if loads != (2 if reload else 1) or (original is not None and (doc != original) != reload):
        raise Failure(stage + ': wrong document or reload count')
    return doc


def run(ctx):
    from test_cold_start import adb, CHROME
    nonce = uuid.uuid4().hex
    prefix = '/' + nonce + '/'
    requests = Queue(maxsize=3)
    loads = 0

    class Site(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            nonlocal loads
            if self.path != prefix+'probe':
                return self.send_error(404)
            loads += 1
            self.send_response(200)
            self.send_header('Content-Type', 'text/html;charset=utf-8')
            self.send_header('Cache-Control', 'no-store')
            self.end_headers()
            self.wfile.write(b'<!doctype html><title>GM system checks</title>')

        def do_POST(self):
            if self.path != prefix+'result':
                return self.send_error(404)
            try:
                length = int(self.headers.get('Content-Length', '0'))
                if not 0 < length <= 1024:
                    return self.send_error(400)
                row = json.loads(self.rfile.read(length))
            except ValueError:
                return self.send_error(400)
            ack = Queue(maxsize=1)
            if requests.full():
                return self.send_error(409)
            requests.put_nowait((row, ack))
            try:
                status = ack.get(timeout=15)
            except Empty:
                status = 504
            self.send_response(status)
            self.end_headers()

    server = ThreadingHTTPServer(('127.0.0.1', 0), Site)
    ctx.defer('server', server.server_close)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    ctx.defer('listener', server.shutdown)
    port = adb('reverse', 'tcp:0', 'tcp:'+str(server.server_port))
    ctx.defer('reverse', adb, 'reverse', '--remove', 'tcp:'+port)
    url = 'http://127.0.0.1:'+port+prefix+'probe'
    script = '// @include '+url+'\n'+(ROOT/'tools/fixtures/userscripts/system.user.js').read_text()
    pid, _, _, query = prepare_browser(ctx, [('system', script)], filtering=False)

    def targets():
        return [x['id'] for x in json.loads(query('list')) if x.get('type') == 'page'
                and x.get('url') == url and re.fullmatch('[a-zA-Z0-9_-]+', x['id'])]

    def retire():
        for target in targets():
            query('close/'+target)
        end = time.monotonic()+6
        while targets():
            if time.monotonic() > end:
                raise Failure('system fixture tab remains')
            time.sleep(.15)

    def probe(role):
        return script_probe(adb, CHROME, nonce, port, role)

    owned = False

    def restore():
        nonlocal owned
        if owned:
            result = probe('clip_restore')
            owned = False
            if result != 'ok':
                raise Failure('clipboard restore: '+result)

    def notice(expected):
        end = time.monotonic()+4
        while True:
            state = probe('notice_state')
            if state == expected:
                return
            if state == 'disabled':
                raise Blocked('Chrome notifications disabled')
            if state in ('duplicate', 'unexpected') or time.monotonic() >= end:
                raise Failure('expected notification '+expected+', got '+state)
            time.sleep(.12)

    ctx.defer('owned system tab', retire)
    ctx.defer('clipboard', restore)
    adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(url),'-p',CHROME)
    original = None
    for stage, (_, expected) in STEPS.items():
        try:
            row, ack = requests.get(timeout=13)
        except Empty:
            raise Failure(stage+': no fixture response') from None
        try:
            doc = validate(stage, row, loads, original)
            if original is None:
                original = doc
            if expected is None:
                result = probe('clip_'+stage)
                if result != 'ok':
                    raise Failure(stage+': clipboard '+result)
                if stage == 'begin':
                    owned = True
                if stage == 'html':
                    restore()
            else:
                notice(expected)
                if stage == 'click' and probe('notice_click') != 'sent':
                    raise Failure('notification action rejected')
            ctx.event('system_check', stage=stage, callbacks=len(row['events']))
        except BaseException:
            ack.put_nowait(409)
            raise
        ack.put_nowait(204)
    if not requests.empty() or len(targets()) != 1 or adb('shell','pidof','-s',CHROME) != pid:
        raise Failure('extra report, tab mismatch or Chrome restart')
    for key in IDS:
        ctx.event('execution', legacy=key, count=1, ok=True)
