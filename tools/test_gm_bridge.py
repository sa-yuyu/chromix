"""Run GM queue and listener regressions in two Chrome tabs using the cold-start fixture."""
import json
import queue
import shlex
import threading
import uuid
from contextlib import ExitStack
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from test_cold_start import CHROME, DB, ROOT, adb, ensure_test_apk, stop


SCRIPT = r'''// ==UserScript==
// @name __ID__
// @include __URL__/reader
// @include __WRITER__/writer
// @run-at document-end
// @inject-into content
// @grant GM.xmlHttpRequest
// @grant GM.xmlhttpRequest
// @grant GM_xmlhttpRequest
// @grant GM.download
// @grant GM.getValue
// @grant GM_setValues
// @grant GM.setValue
// @grant GM.setValues
// @grant GM_setValue
// @grant GM_getValue
// @grant GM_addValueChangeListener
// ==/UserScript==
(async () => {
  const report = result => document.dispatchEvent(new CustomEvent('gm-report', {detail:JSON.stringify(result)}));
  let step = 'writer';
  try {
    if (location.pathname.endsWith('/writer')) {
      const stored = [GM_getValue('localB'), GM_getValue('copy')];
      GM_addValueChangeListener('confirm', async (_, old, value, remote) => {
        if (!remote) return;
        // A hidden reader may poll less often than the old 1.8s delay. Do not
        // revert x until its listener has actually entered the recovery test.
        try {
          await GM.setValue('x', 1);
          const [seen] = await Promise.all([
            fetch('/reader-started', {signal:AbortSignal.timeout(7000)}),
            new Promise(resolve => setTimeout(resolve, 1800)),
          ]);
          if (!seen.ok) throw Error('reader not ready');
          await GM.setValue('x', 0);
          report({stage:'written', at:Date.now(), stored});
        } catch (_) { report({stage:'error', step:'reader acknowledgement or revert'}); }
      });
      await GM.setValues({a: 1, b: 1});
      return;
    }
    step = 'nested writes';
    const local = [];
    GM_addValueChangeListener('localA', () => GM_setValue('localB', 2));
    GM_addValueChangeListener('localB', (_, old, value, remote) => local.push([value,remote]));
    GM_setValues({localA:1, localB:1});
    const immediate = GM_getValue('localB');
    await GM.setValue('copy', immediate);
    step = 'snapshot';
    const data = {nested:{n:1}};
    const first = GM.setValue('snapshot', data);
    data.nested.n = 2;
    const snapshot = GM.getValue('snapshot');
    GM_setValue('snapshot', {nested:{n:3}});
    await first;
    const snapshots = [(await snapshot).nested.n, (await GM.getValue('snapshot')).nested.n];
    step = 'rejections';
    const cycle = {};
    cycle.self = cycle;
    const errors = [], callbacks = [];
    const check = (name, start) => {
      step = name;
      try {
        if (start(() => callbacks.push(name)) !== undefined) errors.push('unexpected handle');
      } catch (error) { errors.push([name,error.name]); }
    };
    check('cycle', () => GM.setValue('bad', cycle));
    check('bigint', () => GM.setValues({bad:1n}));
    check('xhr', () => GM.xmlHttpRequest({}));
    check('alias', onerror => GM.xmlhttpRequest({onerror}));
    check('download', onerror => GM.download({name:12, onerror}));
    check('filename', onerror => GM.download({url:location.href, name:'/', onerror}));
    GM_xmlhttpRequest({onerror:() => callbacks.push('legacy')});
    let legacyThrows = false;
    try { GM_setValue('bad', cycle); } catch (_) { legacyThrows = true; }
    step = 'response order';
    const request = (path, options) => GM.xmlHttpRequest({url:location.href+'/'+path, anonymous:true, ...options});
    const types = ['json','text','arraybuffer','blob'];
    let orders = 0;
    for (const responseType of types) {
      for (const xmlFirst of [true,false]) {
        const label = responseType + (xmlFirst ? ' xml-first' : ' body-first');
        step = label + ' request';
        const r = await request('json', {responseType});
        // Chrome Violentmonkey 2.50.0 consumes a typed body in whichever
        // lazy getter runs first. Re-reading that getter returns the same object.
        step = label + ' first getter';
        const first = xmlFirst ? 'responseXML' : 'response';
        const second = xmlFirst ? 'response' : 'responseXML';
        const value = r[first];
        if (value == null || r[second] !== null || value !== r[first]) throw Error(responseType);
        step = label + ' decode';
        const json = responseType === 'json' ? value : JSON.parse(responseType === 'text' ? value :
          responseType === 'blob' ? await value.text() : new TextDecoder().decode(value));
        if (json.n !== 42) throw Error(responseType);
        orders++;
      }
    }
    for (const responseType of ['', 'text', 'json']) {
      for (const phase of ['control', 'progress', 'done']) {
        step = 'immediate read ' + responseType + ' ' + phase;
        const reads = [];
        const r = await request('json', {responseType,
          onprogress(e) { if (phase === 'progress') reads.push(e.response); },
          onreadystatechange(e) { if (phase === 'done' && e.readyState === 4) reads.push(e.response); },
          onload(e) { reads.push(e.response); }
        });
        if (reads.length !== (phase === 'control' ? 1 : 2) || reads.some(v => v !== r.response)
            || (responseType === 'json' ? r.response : JSON.parse(r.response)).n !== 42)
          throw Error('response lost after early read');
      }
    }
    step = 'XML and document';
    const xml = await request('xml');
    const doc = await request('xml', {responseType:'document'});
    const documents = xml.responseXML.documentElement.textContent === '42' && xml.response === '<value>42</value>'
      && !!doc.responseXML && doc.response === doc.responseXML && doc.response.contentType === 'text/html';
    step = 'delayed progress';
    let firstProgress, progressCount = 0;
    const full = await request('chunks', {responseType:'text', onprogress(e) {
      if (e.loaded > 0 && !firstProgress) firstProgress = e;
      progressCount++;
    }});
    const snapshotOK = progressCount > 1 && full.response.length === 655360 && firstProgress.loaded < full.response.length
      && firstProgress.response === full.response && firstProgress.responseText === full.response.slice(0,firstProgress.loaded);
    step = 'rejected callbacks';
    const unhandled = [], ran = [], handled = [], watched = new Map();
    const observe = e => {
      if (watched.has(e.promise)) {
        e.preventDefault();
        unhandled.push(watched.get(e.promise));
      } else if (e.reason?.message?.startsWith('gm-probe-')) unhandled.push(e.reason.message);
    };
    window.addEventListener('unhandledrejection', observe);
    watched.set(GM.download({onerror: () => handled.push('invalid')}), 'invalid');
    const cancel = request('json', {onabort: () => handled.push('abort')});
    watched.set(cancel, 'abort');
    cancel.abort();
    // An unrelated callback must not mask a rejection the script did not handle.
    watched.set(Promise.reject(new Error('control')), 'control');
    const fail = async kind => { await Promise.resolve(); ran.push(kind); throw Error('gm-probe-' + kind); };
    GM_addValueChangeListener('callbackProbe', () => fail('listener'));
    await GM.setValue('callbackProbe', 1);
    const probe = await request('json', {responseType:'json', onload:() => fail('xhr')});
    await new Promise(resolve => setTimeout(resolve, 150));
    window.removeEventListener('unhandledrejection', observe);
    const asyncOK = ran.join(',') === 'listener,xhr' && probe.response.n === 42;
    if (handled.join(',') !== 'invalid,abort' || unhandled.join(',') !== 'control')
      throw Error('transfer rejection delivery');
    step = 'upload';
    const limit = 16 * 1024 * 1024;
    const post = (data, headers) => GM.xmlHttpRequest({method:'POST', url:location.href, data, headers});
    const body = new ArrayBuffer(limit);
    if ((await post(body)).status !== 200) throw Error('upload at limit');
    let rejected = false, oversized = false;
    try {
      await post(new ArrayBuffer(limit + 1));
    } catch (e) { oversized = String(e.error || e.message || e).includes('Request body exceeds'); }
    // A valid body can still exceed the bridge budget with oversized metadata.
    try {
      await post(body, {'X-Padding':'x'.repeat(256 * 1024)});
    } catch (e) { rejected = String(e.error || e.message || e).includes('bridge size limit'); }
    await GM.setValues({after:42, x:0});
    const res = await post('x'.repeat(640*1024));
    const events = [];
    let began = 0;
    GM_addValueChangeListener('x', (_, old, value, remote) => {
      if (!remote) return;
      if (value === 1) {
        // Hold only the test renderer through both 5s CDP attempts. The writer
        // runs on another site so it can revert the key while the reply is lost.
        began = Date.now();
        document.dispatchEvent(new Event('probe-busy'));
        const until = performance.now() + 10600;
        while (performance.now() < until) {}
        document.dispatchEvent(new Event('probe-resumed'));
      } else if (began) {
        document.dispatchEvent(new Event('probe-recovered'));
        const recovery = {stage:'recovered', began, at:Date.now(), x:GM_getValue('x')};
        // A queued callback can still run after the connection that sent it was closed.
        GM.setValue('afterRecovery', true).then(() => report(recovery),
          () => report({stage:'error', step:'post-recovery write'}));
      }
    });
    GM_addValueChangeListener('b', (_, old, value, remote) => events.push([value,remote]));
    GM_addValueChangeListener('a', (_, old, value, remote) => {
      if (!remote) return;
      GM_setValue('b', 2);
      GM.setValue('confirm', true).then(() => report({stage:'confirmed', events, b:GM_getValue('b')}));
    });
    report({stage:'ready', rejected, oversized, after:GM_getValue('after'), status:res.status,
      immediate, local, snapshots, errors, callbacks, legacyThrows, orders, documents, snapshotOK, asyncOK});
  } catch (err) {
    const reason = String(err?.error || err?.message || 'unknown');
    const kind = /timeout|timed out|超时/i.test(reason) ? 'timeout' : /closed|reset|EOF|end of stream|broken pipe/i.test(reason) ? 'connection' : /授权|权限|denied/i.test(reason) ? 'authorization' : 'other';
    report({stage:'error', step, kind, status:Number(err?.status) || 0});
  }
})();'''


def main():
    key = 'chromix-cold-' + uuid.uuid4().hex
    events = queue.Queue()
    uploads = []
    gets = []
    rows = []
    timeline = []
    reader_started = threading.Event()

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args): pass

        def do_GET(self):
            if self.path == '/reader-started':
                self.send_response(204 if reader_started.wait(6) else 408)
                self.send_header('Cache-Control', 'no-store')
                self.end_headers()
                return
            case = self.path.rsplit('/', 1)[-1]
            if case in ('json', 'xml', 'chunks'):
                gets.append(case)
                mime, body = {'json': ('application/json', b'{"n":42}'),
                              'xml': ('application/xml', b'<value>42</value>'),
                              'chunks': ('text/plain', b'0123456789' * 65536)}[case]
                self.send_response(200)
                self.send_header('Content-Type', mime)
                self.send_header('Content-Length', str(len(body)))
                self.send_header('Connection', 'close')
                self.end_headers()
                self.wfile.write(body)
                return
            self.send_response(200)
            self.send_header('Content-Type', 'text/html')
            self.end_headers()
            self.wfile.write(b'''<body>Chromix GM bridge test<script>
              for (const name of ['probe-busy', 'probe-resumed', 'probe-recovered']) {
                document.addEventListener(name, () => fetch('/trace', {method:'POST',
                  body:JSON.stringify({name, at:Date.now(), hidden:document.hidden})}));
              }
              document.addEventListener('gm-report', e => fetch('/report', {method:'POST',body:e.detail}));
            </script>''')

        def do_POST(self):
            n = int(self.headers['Content-Length'])
            data = self.rfile.read(n)
            if self.path == '/report': events.put(json.loads(data))
            elif self.path == '/trace':
                event = json.loads(data)
                timeline.append(event)
                if event['name'] == 'probe-busy': reader_started.set()
                print('reader', event, flush=True)
            else: uploads.append(len(data))
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b'ok')

    apk = ensure_test_apk()
    uid = adb('shell', 'su', '-c', shlex.quote('stat -c %u ' + DB))
    if not uid.isdecimal(): raise RuntimeError('Invalid Chrome UID')

    def fixture(op, source=None):
        cmd = shlex.join(['app_process', '/system/bin', 'io.github.chromix.script.ColdStartFixture', DB, op, key])
        adb('shell','-T','su',uid,'-c',shlex.quote(f'CLASSPATH={shlex.quote(apk)} ' + cmd),source=source)

    with ExitStack() as cleanup:
        server = cleanup.enter_context(ThreadingHTTPServer(('127.0.0.1',0), Handler))
        threading.Thread(target=server.serve_forever,daemon=True).start()
        cleanup.callback(server.shutdown)
        port = adb('reverse','tcp:0',f'tcp:{server.server_port}')
        cleanup.callback(adb,'reverse','--remove','tcp:'+port)
        url = f'http://127.0.0.1:{port}/{key}'
        stop()
        cleanup.callback(fixture,'remove')
        cleanup.callback(stop)
        writer = url.replace('127.0.0.1', 'localhost')
        fixture('install',SCRIPT.replace('__URL__',url).replace('__WRITER__',writer).replace('__ID__',key))
        for tab in ('reader','writer'):
            target = url if tab == 'reader' else writer
            adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',target+'/'+tab,
                '--ez','com.android.browser.create_new_tab','true','-p',CHROME)
            for _ in range(1 if tab == 'reader' else 3):
                try:
                    row = events.get(timeout=20)
                except queue.Empty:
                    raise TimeoutError(f'{tab}: received {[r["stage"] for r in rows]}, reader={timeline}') from None
                rows.append(row)
                print(row, flush=True)
                if row['stage'] == 'error':
                    raise RuntimeError(f'{tab}: GM fixture failed: row={row}, reader={timeline}, GETs={gets}')
        assert uploads == [16*1024*1024, 640*1024], uploads
        assert rows[0] == dict(stage='ready',rejected=True,oversized=True,after=42,status=200,
                               orders=8, documents=True, snapshotOK=True, asyncOK=True,
                               immediate=1,local=[[2,False],[1,False]],snapshots=[1,3],legacyThrows=True,
                               errors=[['cycle','Error'],['bigint','TypeError'],['xhr','Error']],
                               callbacks=['alias','download','filename','legacy'])
        stages = {r['stage']:r for r in rows}
        assert stages['written']['stored'] == [1,1]
        recovery = stages['recovered']
        assert recovery['x'] == 0 and recovery['began'] < stages['written']['at'] < recovery['began'] + 10000
        assert recovery['at'] - recovery['began'] >= 10600
        assert dict(stage='confirmed',events=[[2,False]],b=2) in rows
    report = ROOT/'build/reports/gm-bridge-device.json'
    report.parent.mkdir(parents=True, exist_ok=True)
    report.write_text(json.dumps(dict(rows=rows, uploads=uploads, reader=timeline),indent=2)+'\n')


if __name__ == '__main__':
    main()
