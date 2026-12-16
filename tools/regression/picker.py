"""Exercise the real system document picker with run-owned files only."""
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import shlex
import threading
import time
import uuid

from regression.pages import prepare_browser
from regression.plan import ROOT
from regression.runner import Blocked, Failure

PACKAGES = ('com.android.documentsui', 'com.google.android.documentsui')
PAGE = b'''<!doctype html><meta name=viewport content="width=device-width,initial-scale=1">
<button disabled style="position:fixed;inset:0">Save as</button>'''
DIGEST = hashlib.sha256('保存位置 中文 😀'.encode()).hexdigest()


def picker_window(dump):
    activity = re.split(r'(?m)^\s*ACTIVITY ', dump)[-1]
    if any(activity.startswith(pkg+'/com.android.documentsui.picker.PickActivity ') for pkg in PACKAGES):
        return activity
    return ''


def picker_button(window, filename):
    """Accumulate visible parent offsets from the picker activity's View Hierarchy."""
    if filename not in window:
        return None
    parents, buttons = [], []
    for line in window.splitlines():
        row = re.match(r'^( +)[\w.$]+\{\w+ (\S+) \S+ (-?\d+),(-?\d+)-(-?\d+),(-?\d+)', line)
        if not row:
            continue
        depth, flags = len(row[1]), row[2]
        while parents and parents[-1][0] >= depth:
            parents.pop()
        _, x, y, visible = parents[-1] if parents else (0, 0, 0, True)
        left, top, right, bottom = map(int, row.groups()[2:])
        visible = visible and flags.startswith('V') and right > left and bottom > top
        parents.append((depth, x+left, y+top, visible))
        if visible and 'android:id/button1' in line and 'C' in flags and 'E' in flags:
            buttons.append((x+(left+right)//2, y+(top+bottom)//2))
    return buttons[0] if len(buttons) == 1 else None


def validate(rows):
    expected = [{'stage':'ready'}, {'stage':'save','ok':True,'calls':['load','end']},
                {'stage':'cancel','ok':True,'calls':['abort','end']}, {'stage':'done','calls':['abort','end']}]
    if rows != expected[:len(rows)]:
        raise Failure('unexpected picker report at step '+str(len(rows)))


def run(ctx):
    from test_cold_start import adb as bound_adb, CHROME
    from subprocess import CalledProcessError
    def adb(*args):
        try:
            return bound_adb(*args)
        except CalledProcessError:
            raise Failure('adb operation failed: '+args[0]+' '+args[1].split()[0]) from None
    nonce = uuid.uuid4().hex
    prefix = '/'+nonce+'/'
    stem = 'cx-'+nonce+'-'
    path = '/sdcard/Download/'+stem
    rows = []
    changed = threading.Condition()
    loads = 0

    class Site(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            nonlocal loads
            if self.path != prefix+'picker':
                return self.send_error(404)
            with changed:
                loads += 1
            self.send_response(200)
            self.send_header('Content-Type','text/html;charset=utf-8')
            self.send_header('Cache-Control','no-store')
            self.end_headers()
            self.wfile.write(PAGE)

        def do_POST(self):
            if self.path != prefix+'result':
                return self.send_error(404)
            try:
                length = int(self.headers.get('Content-Length','0'))
                if not 0 < length <= 512:
                    return self.send_error(400)
                row = json.loads(self.rfile.read(length))
            except ValueError:
                return self.send_error(400)
            self.send_response(204)
            self.end_headers()
            with changed:
                rows.append(row)
                changed.notify_all()

    def wait(n):
        with changed:
            if not changed.wait_for(lambda: len(rows) >= n, 12):
                raise Failure('missing picker report '+str(n))
            if loads != 1:
                raise Failure('picker page reloaded')
            validate(rows)

    def files():
        return adb('shell', 'for f in '+path+'*; do if [ -f "$f" ]; then sha256sum "$f"; fi; done')

    def clean():
        adb('shell', 'rm -f '+path+'*')
        if files():
            raise Failure('picker files remain')

    if files():
        raise Blocked('picker files already exist')
    ctx.defer('picker files', clean)
    server = ThreadingHTTPServer(('127.0.0.1', 0), Site)
    ctx.defer('server', server.server_close)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    ctx.defer('listener', server.shutdown)
    port = adb('reverse', 'tcp:0', 'tcp:'+str(server.server_port))
    ctx.defer('reverse', adb, 'reverse', '--remove', 'tcp:'+port)
    url = 'http://127.0.0.1:'+port+prefix+'picker'
    script = '// @include '+url+'\n'+(ROOT/'tools/fixtures/userscripts/picker.user.js').read_text()
    pid, width, height, query = prepare_browser(ctx, [('picker', script)], filtering=False)

    def targets():
        return [x['id'] for x in json.loads(query('list')) if x.get('type') == 'page'
                and x.get('url') == url and re.fullmatch('[a-zA-Z0-9_-]+',x['id'])]

    def window():
        if any(focused(pkg) for pkg in PACKAGES):
            return picker_window(adb('shell', 'dumpsys activity top'))
        return ''

    def retire():
        for _ in range(2):
            if stem not in window():
                break
            adb('shell', 'input', 'keyevent', 'BACK')
            time.sleep(.45)
        for target in targets():
            query('close/'+target)
        until = time.monotonic()+5
        while targets():
            if time.monotonic() > until:
                raise Failure('picker tab remains')
            time.sleep(.2)

    def focused(package):
        return package+'/' in adb('shell','dumpsys activity activities | grep -i resumedactivity | head -4')

    def picker(filename):
        end = time.monotonic()+9
        previous = None
        while time.monotonic() < end:
            activity = window()
            button = picker_button(activity, filename)
            if button and button == previous:
                if not re.search(r'(?i)downloads?|下载', activity):
                    raise Blocked('select Downloads folder before testing')
                if 0 < button[0] < width and 0 < button[1] < height:
                    return button
            previous = button
            time.sleep(.25)
        raise Failure('document picker not recognized')

    ctx.defer('owned picker tab', retire)
    adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(url),'-p',CHROME)
    wait(1)
    for i, stage in enumerate(('save','cancel')):
        until = time.monotonic()+6
        while len(targets()) != 1 or not focused(CHROME) or adb('shell','pidof','-s',CHROME) != pid:
            if time.monotonic() >= until:
                raise Blocked(f'{stage}: tabs={len(targets())} foreground={focused(CHROME)}')
            time.sleep(.15)
        ctx.event('picker', step=stage)
        adb('shell','input','tap',str(width//2),str(height//2))
        x,y = picker(stem+stage+'.txt')
        if stage == 'save':
            adb('shell','input','tap',str(x),str(y))
        else:
            adb('shell','input','keyevent','BACK')
            time.sleep(.5)
            if stem+stage+'.txt' in window():
                adb('shell','input','keyevent','BACK')
        wait(2+i)
        if files().split() != [DIGEST,path+'save.txt']:
            raise Failure(stage+': unexpected saved file or digest')
    wait(4)
    for key in ('download_saveas','download_saveas_cancel'):
        ctx.event('execution', legacy=key, count=1, ok=True)
