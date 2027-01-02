"""Run after building and installing Debug. Requires the same test phone as test_cold_start.
Run the same navigation sequence in a fresh Chrome process for each script scope.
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
from urllib.request import urlopen
import uuid

from test_cold_start import CHROME, ROOT, adb, install_fixture, stop
import debug_settings


def navigation_waits(pid):
    logs = adb('shell', 'logcat', '-d', '--pid=' + pid, '-s', 'LSPosedFramework:I')
    return re.findall(r'STARTUP_NAVIGATION ready=(true|false) waitMs=(\d+)', logs)


def check_waits(rounds, noframes, before, waits):
    # Cold, warm, next tab and both burst tabs. Same-tab navigation reuses the registration.
    matched = rounds + 4
    errors = []
    if len(before) != matched:
        errors.append(f'expected {matched} waits before unmatched, got {len(before)}')
    if waits[:len(before)] != before:
        errors.append('navigation wait log changed before unmatched')
    # A matching child may appear before the parent URL is known.
    extra = int(not noframes)
    if len(waits) - len(before) != extra:
        errors.append(f'expected {extra} unmatched waits, got {len(waits) - len(before)}')
    if any(ready != 'true' for ready, _ in waits):
        errors.append('navigation ready=false')
    return errors


def close_pages(urls):
    port = adb('forward', 'tcp:0', 'localabstract:chrome_devtools_remote')
    try:
        def query(path):
            with urlopen('http://127.0.0.1:' + port + '/json/' + path, timeout=5) as response:
                return response.read()

        def owned():
            return [t['id'] for t in json.loads(query('list')) if t.get('type') == 'page'
                    and t.get('url') in urls and re.fullmatch('[a-zA-Z0-9_-]+', t['id'])]

        for target in owned():
            query('close/' + target)
        deadline = time.monotonic() + 5
        while owned():
            if time.monotonic() >= deadline:
                raise RuntimeError('warm navigation pages still open')
            time.sleep(.1)
    finally:
        adb('forward', '--remove', 'tcp:' + port)


def run_scope(rounds, *, noframes):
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
                events.put((name, {k: query[k][0] for k in ('first', 'count', 'gm', 'nav', 'history') if k in query}))
                body = b'ok'
            elif url.path.endswith('/gm'):
                body = b'ok'
            else:
                body = b'''<!doctype html><script>
const first = document.documentElement.dataset.runs || '0';
setTimeout(async () => {
  await fetch(location.pathname + '/report?' + new URLSearchParams({first,
    count: document.documentElement.dataset.runs || 0, gm: document.documentElement.dataset.gm || 0,
    history: history.length, nav: performance.getEntriesByType('navigation')[0].type}));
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
        if noframes:
            source = source.replace('// @run-at', '// @noframes\n// @run-at')
        stop()
        # Any other early subframe script would require a wait even on 'unmatched'.
        cleanup.callback(helper, 'warm-remove', key)
        cleanup.callback(stop)
        isolated = int(helper('warm-install', key, source))
        cleanup.callback(close_pages, {base + name for name in expected})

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
        before = None
        try:
            launch('match/cold')
            collect('match/cold')
            pid = adb('shell', 'pidof', '-s', CHROME)
            # Filtering can independently defer the unmatched tab, masking @noframes.
            if debug_settings.broadcast('get', key='adblock.enabled')['enabled']:
                cleanup.callback(debug_settings.broadcast, 'set', 'true', key='adblock.enabled')
                receipt = debug_settings.broadcast('set', 'false', key='adblock.enabled')
                debug_settings.wait_applied(receipt, 20)
            time.sleep(5.1)
            for name in warm:
                launch(name)
                collect(name)
            launch('match/next-tab')
            collect('match/next-tab', 'match/next-tab/same-tab')
            launch('match/burst-a')
            launch('match/burst-b')
            collect('match/burst-a', 'match/burst-b')
            if debug_settings.broadcast('get', key='adblock.enabled')['enabled']:
                errors.append('filtering active before unmatched')
            before = navigation_waits(pid)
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
            waits = navigation_waits(pid or current_pid)
        except subprocess.SubprocessError as error:
            errors.append('process/log check failed: ' + type(error).__name__)
        if before is not None:
            errors.extend(check_waits(rounds, noframes, before, waits))
        for name in expected:
            row = rows.setdefault(name, {})
            path = prefix + name
            n = int(name != 'unmatched')
            row.update(gets=counts[path], reports=counts[path + '/report'], requests=counts[path + '/gm'])
            row['passed'] = (row['gets'] == row['reports'] == 1 and row['requests'] == n
                             and row.get('history') == ('2' if name.endswith('/same-tab') else '1')
                             and row.get('nav') == 'navigate' and row.get('first') == row.get('count') == row.get('gm') == str(n))
            if name not in started:
                row['status'] = 'not_run'
            elif name in pending:
                row['status'] = 'timeout'
            else:
                row['status'] = 'passed' if row['passed'] else 'failed'
            if name in started and not row['passed']:
                print(name, row, flush=True)
    return dict(passed=not errors and all(row['passed'] for row in rows.values()),
                errors=errors, missing=sorted(pending), pid=pid, finalPid=current_pid,
                noframes=noframes, isolatedScripts=isolated,
                waitsBeforeUnmatched=len(before) if before is not None else None,
                expectedWaits=rounds + 4 + int(not noframes), waits=waits, rows=rows)


def run(rounds, folder=None):
    folder = folder or ROOT / 'build/reports/warm-navigation' / uuid.uuid4().hex
    folder.mkdir(parents=True, exist_ok=True)
    passed = True
    for scope, noframes in [('frames', False), ('noframes', True)]:
        print('Warm navigation:', scope, flush=True)
        report = run_scope(rounds, noframes=noframes)
        output = folder / ('warm-' + scope + '.json')
        output.write_text(json.dumps(report, indent=2) + '\n')
        for error in report['errors']:
            print(error, flush=True)
        print(output, report['waits'], flush=True)
        passed = passed and report['passed']
    return passed


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--rounds', type=int, default=10)
    args = parser.parse_args()
    if args.rounds < 1:
        parser.error('--rounds must be positive')
    raise SystemExit(int(not run(args.rounds)))
