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
import threading
import time
from urllib.parse import parse_qs, urlsplit
import uuid

from test_cold_start import CHROME, ROOT, adb, install_fixture, stop
import debug_settings


def run(rounds):
    helper = install_fixture()
    key = 'chromix-cold-' + uuid.uuid4().hex
    events = queue.Queue()
    hits = Counter()

    class Site(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            url = urlsplit(self.path)
            if not url.path.startswith('/' + key + '/'):
                self.send_error(404)
                return
            hits[url.path] += 1
            if url.path.endswith('/report'):
                events.put((url.path[:-7], {k: v[0] for k, v in parse_qs(url.query).items()}))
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

        def collect(count):
            for _ in range(count):
                path, event = events.get(timeout=12)
                name = path[len(key) + 2:]
                rows[name] = event
                print(name, event, flush=True)

        launch('match/cold')
        collect(1)
        adblock_on = debug_settings.broadcast('get', key='adblock.enabled')['enabled']
        pid = adb('shell', 'pidof', '-s', CHROME)
        time.sleep(5.1)
        warm = [f'match/{i}' for i in range(rounds)]
        for name in warm:
            launch(name)
            collect(1)
        launch('match/next-tab')
        collect(2)
        launch('match/burst-a')
        launch('match/burst-b')
        collect(2)
        launch('unmatched')
        collect(1)
        if adb('shell', 'pidof', '-s', CHROME) != pid:
            raise RuntimeError('Chrome restarted during the test')
        logs = adb('shell', 'logcat', '-d', '--pid=' + pid, '-s', 'LSPosedFramework:I')
        waits = re.findall(r'STARTUP_NAVIGATION ready=(true|false) waitMs=(\d+)', logs)
        expected = set(warm + ['match/cold', 'match/next-tab', 'match/next-tab/same-tab',
                               'match/burst-a', 'match/burst-b', 'unmatched'])
        for name, row in rows.items():
            path = '/' + key + '/' + name
            n = int(name != 'unmatched')
            row.update(gets=hits[path], reports=hits[path + '/report'], requests=hits[path + '/gm'])
            row['passed'] = (row['gets'] == row['reports'] == 1 and row['requests'] == n
                             and row['nav'] == 'navigate' and row['first'] == row['count'] == row['gm'] == str(n))
        output = ROOT / 'build/reports/warm-navigation' / (uuid.uuid4().hex + '.json')
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_text(json.dumps(dict(rows=rows, waits=waits), indent=2) + '\n')
        print(output, waits)
        expected_waits = rounds + 5 if adblock_on else rounds + 4
        return (rows.keys() == expected and all(row['passed'] for row in rows.values())
                and len(waits) == expected_waits and all(v == 'true' for v, _ in waits))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--rounds', type=int, default=10)
    args = parser.parse_args()
    if args.rounds < 1:
        parser.error('--rounds must be positive')
    raise SystemExit(int(not run(args.rounds)))
