"""Run after building and installing Debug. Requires the same test phone as test_cold_start.
Opens fresh local tabs in one Chrome process after the cold-start window expires.
"""

import argparse
from collections import Counter
from contextlib import ExitStack
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import queue
import re
import subprocess
import threading
import time
from urllib.parse import parse_qs, urlsplit
import uuid

from test_cold_start import CHROME, ROOT, adb, install_fixture, stop
import debug_settings


def run(rounds):
    helper = install_fixture()
    key = 'chromix-cold-' + uuid.uuid4().hex
    prefix = '/' + key + '/'
    warm = [f'match/{i}' for i in range(rounds)]
    expected = ['match/cold', *warm, 'match/next-tab', 'match/next-tab/same-tab',
                'match/burst-a', 'match/burst-b', 'unmatched']
    events = queue.Queue()
    hits = Counter()
    lock = threading.Lock()

    class Site(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            url = urlsplit(self.path)
            name = url.path[len(prefix):].removesuffix('/report').removesuffix('/gm')
            if not url.path.startswith(prefix) or name not in expected:
                self.send_error(404)
                return
            with lock:
                hits[url.path] += 1
            if url.path.endswith('/report'):
                query = parse_qs(url.query)
                events.put((name, {k: query[k][0] for k in ('first', 'count', 'gm', 'nav') if k in query}))
                body = b'ok'
            elif url.path.endswith('/gm'):
                body = b'ok'
            else:
                body = b'''<!doctype html><script>
const first = document.documentElement.dataset.runs || '0';
setTimeout(async () => {
  await fetch(location.pathname + '/report?' + new URLSearchParams({first,
    count: document.documentElement.dataset.runs || 0, gm: document.documentElement.dataset.gm || 0,
    nav: performance.getEntriesByType('navigation')[0].type}));
  if (location.pathname.endsWith('/next-tab')) location.assign(location.pathname + '/same-tab');
}, 1100);
</script><body>Chromix warm navigation test</body>'''
            self.send_response(200)
            self.send_header('Content-Type', 'text/html')
            self.send_header('Cache-Control', 'no-store')
            self.end_headers()
            self.wfile.write(body)

    with ExitStack() as cleanup:
        server = cleanup.enter_context(ThreadingHTTPServer(('127.0.0.1', 0), Site))
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cleanup.callback(server.shutdown)
        port = adb('reverse', 'tcp:0', f'tcp:{server.server_port}')
        cleanup.callback(adb, 'reverse', '--remove', 'tcp:' + port)
        base = f'http://127.0.0.1:{port}/{key}/'
        source = f'''// ==UserScript==
// @name {key}
// @include {base}match/*
// @run-at document-start
// @inject-into content
// @grant GM.xmlHttpRequest
// @connect 127.0.0.1
// ==/UserScript==
''' + '''function mark() {
  const data = document.documentElement.dataset;
  data.runs = Number(data.runs || 0) + 1;
  GM.xmlHttpRequest({method:'GET', url:location.href + '/gm', anonymous:true})
    .then(r => { if (r.status === 200) data.gm = '1'; });
}
if (document.documentElement) mark();
else {
  const observer = new MutationObserver(() => {
    if (document.documentElement) { observer.disconnect(); mark(); }
  });
  observer.observe(document, {childList:true});
}'''
        stop()
        cleanup.callback(helper, 'remove', key)
        cleanup.callback(stop)
        helper('install', key, source)

        def launch(name):
            adb('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', base + name,
                '--ez', 'create_new_tab', 'true', '-p', CHROME)

        rows = {}
        started = set()
        pending = set()
        errors = []

        def collect(*names):
            started.update(names)
            pending.update(names)
            # Keep the 12 s per-page budget. Duplicates cannot consume another
            # page's slot or extend its timeout, even if burst reports arrive reversed.
            deadline = time.monotonic() + 12
            while pending:
                name, event = events.get(timeout=max(0, deadline - time.monotonic()))
                if name not in pending:
                    errors.append('unexpected or duplicate report: ' + name)
                    continue
                pending.remove(name)
                rows[name] = event
                print(name, event, flush=True)
                deadline = time.monotonic() + 12

        pid = None
        expected_waits = None
        try:
            launch('match/cold')
            collect('match/cold')
            adblock_on = debug_settings.broadcast('get', key='adblock.enabled')['enabled']
            expected_waits = rounds + 5 if adblock_on else rounds + 4
            pid = adb('shell', 'pidof', '-s', CHROME)
            time.sleep(5.1)
            for name in warm:
                launch(name)
                collect(name)
            launch('match/next-tab')
            collect('match/next-tab', 'match/next-tab/same-tab')
            launch('match/burst-a')
            launch('match/burst-b')
            collect('match/burst-a', 'match/burst-b')
            launch('unmatched')
            collect('unmatched')
        except queue.Empty:
            errors.append('report timeout: ' + ', '.join(sorted(pending)))

        with lock:
            counts = hits.copy()
        waits = []
        current_pid = None
        try:
            current_pid = adb('shell', 'pidof', '-s', CHROME)
            if pid and current_pid != pid:
                errors.append('Chrome restarted during the test')
            logs = adb('shell', 'logcat', '-d', '--pid=' + (pid or current_pid), '-s', 'LSPosedFramework:I')
            waits = re.findall(r'STARTUP_NAVIGATION ready=(true|false) waitMs=(\d+)', logs)
        except subprocess.SubprocessError as error:
            errors.append('process/log check failed: ' + type(error).__name__)
        if expected_waits is not None and len(waits) != expected_waits:
            errors.append(f'expected {expected_waits} navigation waits, got {len(waits)}')
        if any(v != 'true' for v, _ in waits):
            errors.append('navigation ready=false')
        for name in expected:
            row = rows.setdefault(name, {})
            path = prefix + name
            n = int(name != 'unmatched')
            row.update(gets=counts[path], reports=counts[path + '/report'], requests=counts[path + '/gm'])
            row['passed'] = (row['gets'] == row['reports'] == 1 and row['requests'] == n
                             and row.get('nav') == 'navigate' and row.get('first') == row.get('count') == row.get('gm') == str(n))
            if name not in started:
                row['status'] = 'not_run'
            elif name in pending:
                row['status'] = 'timeout'
            else:
                row['status'] = 'passed' if row['passed'] else 'failed'
            if name in started and not row['passed']:
                print(name, row, flush=True)
        passed = not errors and all(row['passed'] for row in rows.values())
        output = ROOT / 'build/reports/warm-navigation' / (uuid.uuid4().hex + '.json')
        output.parent.mkdir(parents=True, exist_ok=True)
        report = dict(passed=passed, errors=errors, missing=sorted(pending), pid=pid, finalPid=current_pid,
                      expectedWaits=expected_waits, waits=waits, rows=rows)
        output.write_text(json.dumps(report, indent=2) + '\n')
        for error in errors:
            print(error, flush=True)
        print(output, waits)
        return passed


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--rounds', type=int, default=10)
    args = parser.parse_args()
    if args.rounds < 1:
        parser.error('--rounds must be positive')
    raise SystemExit(int(not run(args.rounds)))
