"""Exercise GM XHR reuse and replay limits in Chrome. Same device setup as test_cold_start.py."""
import itertools
import json
import queue
import shlex
import threading
import time
import uuid
from contextlib import ExitStack
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from test_cold_start import CHROME, DB, ROOT, adb, ensure_test_apk, stop


CASES = ['implicit10', 'post10', 'keep10', 'implicit11', 'keep', 'close', 'HEAD', 'POST', 'PUT', 'download',
         'truncated', 'fresh', 'twice', 'timeout', 'abort']
SCRIPT = r'''// ==UserScript==
// @name __ID__
// @include __URL__
// @run-at document-end
// @inject-into content
// @grant GM.xmlHttpRequest
// @grant GM.download
// ==/UserScript==
(async () => {
  const rows = [];
  for (const mode of __CASES__) {
    for (let i = 0; i < 5; i++) {
      const path = location.href + '/' + mode + '/' + i;
      const post10 = mode==='post10' || mode==='keep10';
      const warm = await GM.xmlHttpRequest({url:path+'/warm', anonymous:true, timeout:3000,
        ...(post10 ? {method:'POST', data:'warm'} : {})});
      const method = post10 ? 'POST' : ['HEAD','POST','PUT'].includes(mode) ? mode : 'GET';
      const options = {url:path+'/test', method, anonymous:true, timeout:mode==='timeout'?350:3000};
      if (method==='POST' || method==='PUT') options.data = 'test';
      let result = 'error';
      let end;
      const ended = new Promise(resolve => { end = resolve; });
      options.onloadend = () => end(null);
      options.onabort = () => { result = 'abort'; };
      options.ontimeout = () => { result = 'timeout'; };
      const start = performance.now();
      try {
        const task = mode==='download' ? GM.download({...options,name:'gm-probe.bin'}) : GM.xmlHttpRequest(options);
        if (mode==='abort') setTimeout(() => task.abort(), 130);
        if (mode === 'abort' || mode === 'timeout') {
          task.then(() => { result = 'settled'; }, () => { result = 'settled'; });
          await ended;
          await Promise.resolve();
        } else {
          const response = await task;
          result = response.status === 200 && (method==='HEAD' || response.responseText==='ok') ? 'ok' : 'unexpected';
        }
      } catch (_) {}
      rows.push({mode,i,warm:warm.status,result,ms:Math.round(performance.now()-start)});
    }
  }
  // Hold all three workers until the queued requests have settled in the page.
  const get = (path, timeout = 8000) => GM.xmlHttpRequest({url: location.href + path, anonymous:true, timeout});
  const holders = [0,1,2].map(i => get(`/hold/${i}/test`).then(r=>r.status,()=>0));
  await new Promise(resolve => {
    const observer = new MutationObserver(() => { observer.disconnect(); resolve(); });
    observer.observe(document.documentElement, {attributes:true, attributeFilter:['data-held']});
    document.documentElement.dataset.wait = '1';
  });
  const queued = [];
  const probe = async (stage, mode, i) => {
    const callbacks = [];
    const start = performance.now();
    let end;
    const ended = new Promise(resolve => { end = resolve; });
    const options = {onloadend:()=>end(), url:location.href+`/queued/${i}/test`, anonymous:true,
      timeout:mode==='abort'?4000:350,
      ontimeout:()=>callbacks.push('timeout'), onabort:()=>callbacks.push('abort'),
      onload:()=>callbacks.push('load'), onerror:()=>callbacks.push('error')};
    const task = mode==='download' ? GM.download({...options,name:'queue-probe.bin'}) : GM.xmlHttpRequest(options);
    if (mode==='abort') setTimeout(()=>task.abort(), 120);
    let result = 'pending';
    task.then(() => { result = 'success'; }, () => { result = 'rejected'; });
    await ended;
    await Promise.resolve();
    queued.push({stage,mode,callbacks,result,ms:Math.round(performance.now()-start)});
  };
  const checkQueue = stage => Promise.all(['xhr','download','abort'].map((mode,i) => probe(stage,mode,i)));
  await checkQueue('workers');
  // Occupy all eight admitted slots. Cancellations and timeouts in the overflow
  // queue must settle before release and never reach the HTTP fixture.
  const backlog = Array.from({length:6}, (_, i) => get('/backlog/'+i+'/test').then(r=>r.status,()=>0));
  await checkQueue('document');
  document.documentElement.dataset.release = '1';
  const statuses = await Promise.all([...holders,...backlog]);
  const after = await get('/after/0/test');
  document.documentElement.dataset.report = JSON.stringify({rows,queued,statuses,after:after.status});
})();'''


def main():
    key = 'chromix-cold-' + uuid.uuid4().hex
    connections = itertools.count()
    events = queue.Queue()
    seen = []
    release = threading.Event()
    held = threading.Event()
    workers = set()
    lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = 'HTTP/1.1'

        def setup(self):
            super().setup()
            self.cid = next(connections)
            self.connection.settimeout(6)

        def log_message(self, *args):
            pass

        def handle_test(self):
            if self.path == '/' + key:
                self.send_response(200)
                self.send_header('Connection', 'close')
                self.send_header('Content-Type', 'text/html')
                self.end_headers()
                self.wfile.write(b'''<body>GM connection test<script>
                  const root=document.documentElement;
                  new MutationObserver(async ()=>{
                    const r = await fetch('/held',{method:'POST'});
                    if (r.ok) root.dataset.held = '1';
                  }).observe(root,{attributes:true,attributeFilter:['data-wait']});
                  new MutationObserver(()=>fetch('/release',{method:'POST'}))
                    .observe(root,{attributes:true,attributeFilter:['data-release']});
                  new MutationObserver(()=>fetch('/report',{method:'POST',body:root.dataset.report}))
                    .observe(root,{attributes:true,attributeFilter:['data-report']});
                </script>''')
                return
            body = self.rfile.read(int(self.headers.get('Content-Length', 0)))
            if self.path == '/held' and self.command == 'POST':
                self.send_response(204 if held.wait(3) else 503)
                self.end_headers()
                return
            if self.path == '/release' and self.command == 'POST':
                release.set()
                self.send_response(204)
                self.end_headers()
                return
            if self.path == '/report':
                self.send_response(204)
                self.end_headers()
                events.put(json.loads(body))
                return
            if not self.path.startswith('/' + key + '/'):
                self.send_error(404)
                return
            mode, i, phase = self.path.split('/')[-3:]
            seen.append([mode, int(i), phase, self.command, self.cid])
            self.close_connection = True
            if mode in ('post10', 'keep10') and (self.command != 'POST' or body != phase.encode()):
                self.send_error(400)
                return
            if mode == 'hold':
                with lock:
                    workers.add(i)
                    if len(workers) == 3:
                        held.set()
                if not release.wait(6):
                    return
            if mode == 'queued':
                return
            if phase == 'warm':
                self.protocol_version = 'HTTP/1.0' if mode in ('implicit10', 'post10', 'keep10') else 'HTTP/1.1'
                self.close_connection = mode in ('implicit10', 'post10', 'implicit11', 'fresh', 'close', 'HEAD')
            elif mode in ('POST', 'PUT', 'download', 'fresh', 'twice'):
                return  # Drop the connection after receiving the request, before sending headers.
            elif mode in ('timeout', 'abort'):
                time.sleep(0.7)
                return
            self.send_response(200)
            if phase == 'test' or mode in ('close', 'fresh'):
                self.send_header('Connection', 'close')
            elif mode == 'keep10':
                self.send_header('Connection', 'keep-alive')
            self.send_header('Content-Length', '100' if phase == 'test' and mode == 'truncated' else '2')
            self.end_headers()
            if self.command != 'HEAD':
                self.wfile.write(b'ok')

        do_GET = do_HEAD = do_POST = do_PUT = handle_test

    apk = ensure_test_apk()
    uid = adb('shell', 'su', '-c', shlex.quote('stat -c %u ' + DB))
    if not uid.isdecimal():
        raise RuntimeError('Invalid Chrome UID')

    def fixture(op, source=None):
        cmd = shlex.join(['app_process', '/system/bin', 'io.github.chromix.script.ColdStartFixture', DB, op, key])
        adb('shell', '-T', 'su', uid, '-c', shlex.quote(f'CLASSPATH={shlex.quote(apk)} ' + cmd), source=source)

    with ExitStack() as cleanup:
        server = cleanup.enter_context(ThreadingHTTPServer(('127.0.0.1', 0), Handler))
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cleanup.callback(server.shutdown)
        port = adb('reverse', 'tcp:0', f'tcp:{server.server_port}')
        cleanup.callback(adb, 'reverse', '--remove', 'tcp:' + port)
        url = f'http://127.0.0.1:{port}/{key}'
        stop()
        cleanup.callback(fixture, 'remove')
        cleanup.callback(stop)
        fixture('install', SCRIPT.replace('__URL__', url).replace('__ID__', key).replace('__CASES__', json.dumps(CASES)))
        adb('shell', 'am', 'start', '-W', '-a', 'android.intent.action.VIEW', '-d', url, '-p', CHROME)
        result = events.get(timeout=45)
        rows = result['rows']

    report = ROOT / 'build/reports/gm-connection-retry.json'
    report.parent.mkdir(parents=True, exist_ok=True)
    report.write_text(json.dumps(dict(client=rows, server=seen, queued=result['queued'],
                                      held=sorted(workers), statuses=result['statuses'], after=result['after']), indent=2) + '\n')
    print('queued', result['queued'], 'holders', result['statuses'], 'after', result['after'])
    assert workers == {'0', '1', '2'} and release.is_set()
    assert result['statuses'] == [200]*9 and result['after'] == 200
    assert sorted(s[1] for s in seen if s[0] == 'backlog') == list(range(6)), seen
    assert not any(s[0] == 'queued' for s in seen), seen
    for stage in ('workers', 'document'):
        assert sorted(q['mode'] for q in result['queued'] if q['stage'] == stage) == ['abort','download','xhr']
    for q in result['queued']:
        assert q['result'] == 'pending' and q['callbacks'] == ['abort' if q['mode']=='abort' else 'timeout'], q
    assert len(rows) == len(CASES) * 5
    for mode in CASES:
        samples = [r for r in rows if r['mode'] == mode]
        print(mode, [r['result'] for r in samples], [r['ms'] for r in samples])
    for row in rows:
        mode = row['mode']
        hits = [s for s in seen if s[:2] == [mode, row['i']]]
        expected = 'ok' if mode in ('implicit10', 'post10', 'keep10', 'implicit11', 'keep', 'close', 'HEAD') else 'error'
        if mode in ('timeout', 'abort'):
            expected = mode
        assert row['warm'] == 200 and row['result'] == expected, row
        assert [s[2] for s in hits] == ['warm', 'test'] + (['test'] if mode == 'twice' else []), hits
        method = 'POST' if mode in ('post10', 'keep10') else mode if mode in ('POST', 'PUT', 'HEAD') else 'GET'
        assert hits[1][3] == method, hits
        assert (hits[0][-1] != hits[1][-1]) == (mode in ('implicit10', 'post10', 'implicit11', 'close', 'fresh', 'HEAD')), hits
        if mode == 'twice':
            assert hits[1][-1] != hits[2][-1], hits


if __name__ == '__main__':
    main()
