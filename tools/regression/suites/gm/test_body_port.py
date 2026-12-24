"""Check top-level Java ports independently of verified native iframe delivery."""
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import queue
import re
import runpy
import shlex
import threading
import time
import uuid

from regression.plan import ROOT, case
from regression.pages import prepare_browser
from regression.runner import Failure


# Independent of the observed handshakes. Losing native delivery on a verified build must fail.
NATIVE_FRAME_BUILDS = {
    '4241b90810b05d26e9680e6ed87faa1b2c49fd4c',  # 159.0.8154.58 arm64
    '78c0925cfb1a288f8d3f09d775b86f786dee34dc',  # 159.0.8154.80 arm64
    '1291ae5a10324018e84b8c302bb0bef26c29a813',  # 159.0.8154.107 arm64
    '0e8506b0ec015d70284040f1052f2ab5248d4541',  # 159.0.8154.112 arm64
}


@case(id='gm.network.body_port', name='Document MessagePort reuse, concurrent bodies and fallback',
      tags=['network','body_port'], requires=['device','chrome','debug'], timeout=140,
      paths=['tools/watch_oopif.mjs','tools/fixtures/userscripts/body-port.user.js','app/src/main/cpp/message_port.h',
             'app/src/main/cpp/compat/chrome_dynamic.h','app/src/main/cpp/compat/chrome_resolver.h',
             'app/src/main/resources/io/github/chromix/script-port.js',
             'app/src/main/java/io/github/chromix/host/ChromeDexPorts.java',
             'app/src/main/java/io/github/chromix/host/ChromeMessagePort.java',
             'app/src/main/java/io/github/chromix/script/ScriptBodyPort.java'])
def test_body_port(ctx):
    from test_cold_start import adb, CHROME
    path = '/' + uuid.uuid4().hex + '/'
    reports = queue.Queue()
    seen = Counter()
    watcher = """<script>
    let offers = 0, leaks = 0;
    addEventListener('message', e => {
      if (!e.isTrusted || e.source !== null || e.ports.length !== 1) return;
      offers++;
      e.ports[0].onmessage = () => leaks++;
      if (location.pathname.endsWith('fallback')) {
        e.stopImmediatePropagation();
        e.ports[0].close();
      }
    }, true);
    const poll = setInterval(() => {
      const value = document.documentElement.dataset.transfers;
      if (value == null) return;
      clearInterval(poll);
      fetch('report', {method:'POST',body:JSON.stringify([location.pathname.split('/').pop(), +value, offers, leaks])});
    }, 50);
    </script>"""

    class Site(BaseHTTPRequestHandler):
        def log_message(self,*args):
            pass

        def send(self, data, mime):
            self.send_response(200)
            self.send_header('Content-Type', mime)
            self.send_header('Cache-Control','no-store')
            self.send_header('Content-Length',str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):
            if self.path not in [path + name for name in ('top','child','fallback')]:
                return self.send_error(404)
            frame = '<iframe src="' + child + '"></iframe>' if self.path == path + 'top' else ''
            self.send(('<!doctype html>' + watcher + '<body>' + frame).encode(), 'text/html')

        def do_POST(self):
            n = int(self.headers.get('Content-Length', 0))
            if self.path == path+'report' and 0 < n < 128:
                reports.put(json.loads(self.rfile.read(n)))
                return self.send(b'', 'text/plain')
            if self.path != path+'echo' or n != 700003:
                return self.send_error(400)
            data = self.rfile.read(n)
            if len(data) != n or data[0] not in range(11,15) or data != data[:1]*n:
                return self.send_error(400)
            seen[data[0]] += 1
            self.send(data, 'application/octet-stream')

    server = ThreadingHTTPServer(('127.0.0.1',0),Site)
    ctx.defer('server',server.server_close)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    ctx.defer('listener',server.shutdown)
    port = adb('reverse','tcp:0','tcp:'+str(server.server_port))
    ctx.defer('reverse',adb,'reverse','--remove','tcp:'+port)
    root = 'http://127.0.0.1:' + port + path
    child = root.replace('127.0.0.1','localhost') + 'child'
    source = (ROOT/'tools/fixtures/userscripts/body-port.user.js').read_text()
    scripts = [('top and fallback', '// @include '+root+'*\n// @inject-into content\n'+source),
               ('child', '// @include '+child+'\n// @inject-into page\n'+source)]
    pid, _, _, query = prepare_browser(ctx,scripts,filtering=False,isolated=True)
    native = adb('logcat','-d','--pid='+pid,'-s','ChromixDevTools:I','*:S')
    builds = set(re.findall(r'inline prepared .* build=([a-f0-9]{40})\b', native))
    if len(builds) != 1:
        raise Failure('cannot determine native iframe expectation from Chrome build ID')
    build = builds.pop()
    routes = set(re.findall(r'inline prepared .* framePort=(located|unavailable)\b', native))
    if len(routes) != 1:
        raise Failure('missing or ambiguous native iframe locator result')
    child_port = int(routes.pop() == 'located')
    if build in NATIVE_FRAME_BUILDS and not child_port:
        raise Failure('native iframe delivery regressed on a verified build')
    def close():
        for tab in json.loads(query('list')):
            if tab.get('url') in (root+'top',root+'fallback') and re.fullmatch('[a-zA-Z0-9_-]+', tab['id']):
                query('close/'+tab['id'])
    ctx.defer('port test tabs',close)
    results = []
    for mode in ('top','fallback'):
        adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(root+mode),
            '--ez','com.android.browser.create_new_tab','true','-p',CHROME)
        for _ in range(2 if mode=='top' else 1):
            try:
                results.append(reports.get(timeout=25))
            except queue.Empty:
                raise Failure('missing transfer report') from None
        if mode == 'top':
            watch = runpy.run_path(str(ROOT/'tools/test'))['watch_frames']
            with watch(ctx.adb) as observer:
                observed = observer.communicate(input=f'{port} {path}child child\n', timeout=7)[0].strip()
            ctx.event('separate-child', observed=observed == 'child')
            if observed != 'child':
                raise Failure('isolated iframe target missing for the child fixture')
        close()
    for _ in range(30):
        log = adb('logcat','-d','--pid='+pid,'-s','ChromixPort:D','*:S')
        if log.count('closed ready=') >= 3:
            break
        time.sleep(.1)
    ctx.event('body-port', results=results, build=build, expected_child_port=bool(child_port),
              pulls=log.count('acknowledged pull'),
              closed=log.count('closed ready=true'), fallback=log.count('closed ready=false'))
    if sorted(results) != [['child',4,child_port,0],['fallback',1,1,0],['top',4,1,0]]:
        raise Failure('incorrect bytes, handshake count or public port received data')
    if seen != Counter({11:3,12:2,13:2,14:2}) or not reports.empty():
        raise Failure('missing or repeated HTTP request')
    closed = re.findall(r'closed ready=true pulls=(\d+) pushes=(\d+)',log)
    if (len(closed) != 1 + child_port or any(int(up)!=8 or int(down)<8 for up,down in closed)
            or log.count('acknowledged pull') != 4 * (1 + child_port)
            or log.count('closed ready=false') != 2 - child_port):
        raise Failure('private port transfer or release missing')
