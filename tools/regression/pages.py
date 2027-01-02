"""Three-document real navigation checks using the existing approved phone harness."""
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from http.client import HTTPException
import json
import re
import runpy
import shlex
import threading
import time
from urllib.parse import urlsplit, parse_qs
from urllib.request import urlopen
import uuid

from regression.plan import ROOT
from regression.runner import Blocked, Failure, STABLE, save

ASSETS = ROOT / 'tools/fixtures/tab-pressure'
KINDS = ('top', 'cross', 'nested')


class FixtureServer(ThreadingHTTPServer):
    request_queue_size = 128


class Evidence:
    def __init__(self):
        self.counts = Counter()
        self.replies = {}
        self.changed = threading.Condition()

    def record(self, key, value=None):
        with self.changed:
            self.counts[key] += 1
            if value is not None:
                self.replies[key] = value
            self.changed.notify_all()

    def xhr_details(self, n, stage):
        with self.changed:
            row = self.replies.get((n, stage, 'xhr'))
            key = self.replies.get((n, stage, 'visible'), {}).get('key')
            outcome = 'missing' if row is None else row.get('outcome')
            if outcome not in ('load', 'timeout', 'abort', 'error', 'mismatch', 'missing'):
                outcome = 'unknown'
            details = dict(xhr_outcome=outcome, xhr_ms=row.get('ms') if row else None,
                           echo=self.counts[n,key,'echo'])
            health = self.replies.get((n, stage, 'health'), {})
            if self.counts[n,key,'health'] or health:
                details.update(health_get=self.counts[n,key,'health'],
                               health_ok=health.get('ok') if health.get('key') == key else None)
            return details

    def navigation_details(self, n, targets, owned):
        with self.changed:
            source = self.replies.get((n-1, 'load', 'top'), {})
            press = self.replies.get((n-1, 'press', 'top'), {})
            hit = press.get('visible') is True and press.get('doc') == source.get('doc')
            target = None if targets is None else any(owned.get(t.get('url')) == n for t in targets)
            if self.counts[n,'load','top']:
                step = 'loaded'
            elif self.counts[n,'GET','top']:
                step = 'requested'
            elif target:
                step = 'target'
            elif self.counts[n-1,'click','top']:
                step = 'click'
            else:
                step = 'press' if hit else 'unobserved'
            return dict(navigation=step, pressed=hit, target_seen=target,
                        blank_pages=None if targets is None else sum(
                            t.get('url') in ('', 'about:blank') for t in targets))

    def wait_foreground(self, n, wait=3):
        # The last renderer can finish loading before Chrome commits its tab selection.
        with self.changed:
            key = n, 'paint', 'top'
            if not self.changed.wait_for(lambda: key in self.replies, wait):
                raise Failure(f'page {n} foreground not observed')
            paint = self.replies[key]
            if (self.counts[key] != 1 or not paint.get('hit') or not paint.get('focus')
                    or paint.get('doc') != self.replies[n, 'load', 'top']['doc']):
                raise Failure(f'page {n} foreground not stable')

    def check_click(self, source, wait=3):
        key = source, 'click', 'top'
        with self.changed:
            if not self.changed.wait_for(lambda: key in self.replies, wait):
                raise Failure(f'page {source} next link click not observed')
            click = self.replies[key]
            if (self.counts[key] != 1 or click.get('visible') is not True
                    or click['doc'] != self.replies[source, 'load', 'top']['doc']):
                raise Failure(f'page {source} duplicate or misdirected click')

    def check(self, n, stage, scripts, filtering, wait=10):
        keys = [(n, stage, part) for part in ('visible','control','admanager')]
        if scripts:
            keys.append((n, stage, 'xhr'))
            if stage == 'initial':
                keys.append((n, stage, 'value'))
        loads = [(n,'load',k) for k in KINDS]
        with self.changed:
            if not self.changed.wait_for(lambda: all(k in self.replies for k in loads + keys), wait):
                if scripts and (n, 'load', 'top') in self.replies and not self.replies[n, 'load', 'top']['first']:
                    raise Failure(f'page {n} top missing document-start')
                missing = ','.join(k[2] for k in loads + keys if k not in self.replies)
                raise Failure(f'page {n} {stage} missing {missing}')
            if any(self.counts[k] != 1 for k in loads + keys):
                raise Failure(f'page {n} duplicate reports')
            for k in loads:
                r = self.replies[k]
                if self.counts[n, 'GET', k[2]] != 1 or (r['first'], r['runs']) != (int(scripts), int(scripts)):
                    raise Failure(f'page {n} {k[2]} reload or injection mismatch')
            data = {k[2]:self.replies[k] for k in keys}
            if not scripts and any(self.counts[n,stage,k] for k in ('value','xhr')):
                raise Failure(f'page {n} GM active when disabled')
            key = data['visible']['key']
            doc = self.replies[loads[0]]['doc']
            if data['visible'].get('runs',int(scripts)) != int(scripts):
                raise Failure(f'page {n} injection count changed')
            if not data['visible']['visible'] or any(x['doc'] != doc or x['key'] != key for x in data.values()):
                raise Failure(f'page {n} wrong document or request')
            for part, expected in [('control',1), ('admanager', int(not filtering))]:
                response = data[part]
                actual = (self.counts[n,key,part],response['count'],response['event'])
                if actual != (expected, expected, 'load' if expected else 'error'):
                    raise Failure(f'page {n} {stage} {part}: GET/execution/event {actual}')
            if scripts and (not data['xhr']['ok'] or data['xhr'].get('outcome') != 'load'):
                reason = self.xhr_details(n, stage)['xhr_outcome']
                raise Failure(f'page {n} {stage} xhr {reason}')
            if self.counts[n,key,'echo'] != int(scripts) or scripts and stage == 'initial' and not data['value']['ok']:
                raise Failure(f'page {n} {stage} GM mismatch')
            return {k:v['ms'] for k,v in data.items()}


def link_rel(opener, source):
    if opener == 'mixed':
        return 'opener' if source % 2 == 0 else 'noopener'
    return opener


def site(evidence, prefix, total, fault=None, opener='mixed'):
    page = (ASSETS/'page.js').read_text()

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def reply(self, body, mime='text/plain'):
            payload = body.encode()
            self.send_response(200)
            self.send_header('Cache-Control','no-store')
            self.send_header('Content-Type',mime)
            self.send_header('Content-Length',str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def route(self):
            url = urlsplit(self.path)
            match = re.fullmatch(prefix + r'/([0-9]{1,3})/([a-z.\-]+)', url.path)
            if not match or not 1 <= int(match[1]) <= total:
                self.send_error(404)
                return None
            return int(match[1]), match[2], parse_qs(url.query)

        def do_GET(self):
            route = self.route()
            if not route:
                return
            n, name, params = route
            if name in ('control.js','admanager.js','echo','health'):
                key = params.get('probe',[''])[0]
                if not re.fullmatch('[a-z0-9-]{1,60}',key):
                    self.send_error(400)
                    return
                part = name.split('.')[0]
                evidence.record((n,key,part))
                if part in ('echo','health'):
                    self.reply(key)
                else:
                    self.reply(f'window["{part}{key}"]=(window["{part}{key}"]||0)+1;', 'application/javascript')
                return
            kind = params.get('case',[''])[0]
            if name != 'scriptlet-frame' or kind not in KINDS:
                self.send_error(404)
                return
            evidence.record((n,'GET',kind))
            html = '<!doctype html><meta name="viewport" content="width=device-width"><script>'+page+'</script><body>'
            if kind != 'nested' and not (fault == 'missing' and kind == 'cross' and n == 2):
                child = 'cross' if kind == 'top' else 'nested'
                html += f'<iframe style="width:80%;height:60px" src="{self.server.address(n,child)}"></iframe>'
            if kind == 'top' and n < total:
                rel = link_rel(opener, n)
                html += f'<a style="display:block;position:fixed;inset:15% 2%;z-index:5" target="_blank" rel="{rel}" href="{self.server.address(n+1)}">Next {n}</a>'
            self.reply(html,'text/html')

        def do_POST(self):
            route = self.route()
            if not route:
                return
            n, name, _ = route
            if name != 'report' or not 0 < int(self.headers.get('Content-Length',0)) < 2048:
                self.send_error(400)
                return
            row = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
            stage = row['phase']
            part = row['kind'] if stage in ('load', 'paint', 'press', 'click') else row['part']
            evidence.record((n,stage,part),row)
            self.reply('ok')
    return Handler


def prepare_browser(ctx, fixtures, scripts=True, filtering=True, isolated=False, stress=False):
    """Install scoped fixtures and register cleanup before starting the browser."""
    from test_cold_start import adb, stop, install_fixture
    from functools import partial
    import debug_settings as ds
    package = ctx.chrome_package
    if not ctx.chrome_version and (package != STABLE or 'dual_chrome' in ctx.case.tags):
        raise Blocked('missing Chrome version for verified DevTools connection')
    broadcast = partial(ds.broadcast, package=package)
    legacy = runpy.run_path(str(ROOT/'tools/test'))
    stop(package)
    helper = install_fixture(package)
    for name, source in fixtures:
        key = 'chromix-cold-' + uuid.uuid4().hex
        ctx.defer(name, helper, 'remove', key)
        helper('install', key, '// ==UserScript==\n// @name ' + key + '\n' + source)
    ctx.defer('chrome',stop,package)
    if isolated:
        isolation = legacy['isolated_chrome'](ctx.adb, tab_stress=stress, package=package)
        isolation.__enter__()
        ctx.defer('chrome flags',isolation.__exit__,None,None,None)
    legacy['ensure_chrome_debug_receiver'](ctx.adb, package=package)
    for name, enabled in [('userscripts.enabled',scripts), ('adblock.enabled',filtering)]:
        previous = broadcast('get',key=name)['enabled']
        if previous != enabled:
            ctx.defer(name,lambda k,v:broadcast('set',key=k,value=str(v).lower()),name,previous)
            broadcast('set',key=name,value=str(enabled).lower())
            if broadcast('get',key=name)['enabled'] != enabled:
                raise Blocked('setting rejected')
    stop(package)
    legacy['ensure_chrome_debug_receiver'](ctx.adb, package=package)
    legacy['wait_hooks_ready'](ctx.adb, package=package)
    pid = adb('shell','pidof','-s',package)
    if not pid.isdigit():
        raise Blocked('Chrome unavailable')
    size = re.findall(r'(\d+)x(\d+)',adb('shell','wm','size'))[-1]
    width, height = map(int,size)
    if width >= height:
        raise Blocked('portrait required')
    if ctx.chrome_version:
        from regression.chrome import DevTools
        query = DevTools(adb, package, ctx.chrome_version, ctx.event)
        ctx.defer('forward',query.close)
        query.connect(pid)
        return pid, width, height, query
    fw = adb('forward','tcp:0','localabstract:chrome_devtools_remote')
    ctx.defer('forward',adb,'forward','--remove','tcp:'+fw)

    def query(path, timeout=5):
        with urlopen('http://127.0.0.1:'+fw+'/json/'+path,timeout=timeout) as response:
            return response.read()

    return pid, width, height, query


class PageLedger:
    def __init__(self, ctx, total, isolated):
        if not 1 <= total <= 106:
            raise ValueError('page budget exceeded')
        self.path = ctx.folder / (ctx.case.id + '.pages.json')
        self.samples = [n for n in range(1, total+1) if isolated and
                        (total <= 8 or n in (1, 21, 41, 61, 81) or n >= total-13)]
        self.rows = [{'page': n, 'status': 'uncovered'} for n in range(1, total+1)]
        self.flush()

    def flush(self):
        complete = [r for r in self.rows if r['status'] == 'pass']
        metrics = {}
        for key in sorted({k for r in complete for k in r['ms']}):
            values = sorted(r['ms'][key] for r in complete if key in r['ms'])
            metrics[key] = dict(n=len(values), p50=values[(50*len(values)-1)//100],
                                p95=values[(95*len(values)-1)//100])
        save(self.path, dict(planned=len(self.rows), passed=len(complete), samples=self.samples,
                             observed=sum(r['sampled'] for r in complete), timings=metrics, pages=self.rows))

    def mark(self, n, status, **data):
        if not 1 <= n <= len(self.rows) or self.rows[n-1]['status'] != 'uncovered':
            raise Failure('duplicate or unexpected page')
        if status == 'pass' and data['sampled'] != (n in self.samples):
            raise Failure('OOPIF sample mismatch')
        self.rows[n-1].update(status=status, **data)
        self.flush()

    def verify(self):
        if any(r['status'] != 'pass' for r in self.rows):
            raise Failure('incomplete page series')


def recovery_pages(managed, targets):
    # Chrome can start with one new tab already counted by both services.
    # Only budget for that single tab. The probe still checks the exact live counts.
    pages = [t.get('url') for t in targets if t.get('type') == 'page']
    return managed - int(len(pages) == 1 and pages[0] in ('chrome://newtab/', 'chrome-native://newtab/'))


def page_targets(query, timeout=5):
    return [x for x in json.loads(query('list', timeout)) if x.get('type') == 'page'
            and re.fullmatch('[a-zA-Z0-9_-]+', x.get('id', ''))]


def retire_pages(query, owned, wait=12):
    # Close only exact run URLs. Allow a late navigation to commit, but never guess ownership of blank tabs.
    end = time.monotonic() + wait
    quiet = None
    while time.monotonic() < end:
        try:
            pages = page_targets(query, min(2, max(.01, end-time.monotonic())))
        except (OSError, HTTPException, ValueError):
            quiet = None
        else:
            remaining = [x['id'] for x in pages if x.get('url') in owned]
            if remaining:
                quiet = None
            elif quiet is None:
                quiet = time.monotonic()
            elif time.monotonic() - quiet >= .5:
                return
            for target in remaining:
                budget = end-time.monotonic()
                if budget <= 0:
                    break
                try:
                    query('close/'+target, min(1, budget))
                except (OSError, HTTPException):
                    # Chrome may already have removed it. The following list is authoritative.
                    pass
        time.sleep(.15)
    raise Failure('could not verify closure of test pages')


def run(ctx, total, scripts=True, filtering=True, isolated=False, stress=False, fault=None, switch=False, opener='mixed', recovery=None):
    from test_cold_start import adb, CHROME
    managed = total
    watch_frames = runpy.run_path(str(ROOT/'tools/test'))['watch_frames'] if isolated else None
    prefix = '/' + uuid.uuid4().hex
    evidence = Evidence()
    server = FixtureServer(('127.0.0.1',0),site(evidence,prefix,total,fault,opener))
    ctx.defer('server', server.server_close)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    ctx.defer('listener',server.shutdown)
    port = adb('reverse','tcp:0','tcp:'+str(server.server_port))
    ctx.defer('reverse',adb,'reverse','--remove','tcp:'+port)

    def address(n, kind='top'):
        host = 'localhost' if kind == 'cross' else '127.0.0.1'
        return f'http://{host}:{port}{prefix}/{n}/scriptlet-frame?case={kind}'
    server.address = address
    fixtures = []
    for name, meta, source in [
        ('mark','// @grant unsafeWindow','unsafeWindow.chromixMark=(unsafeWindow.chromixMark||0)+1;'),
        ('gm','// @noframes\n// @grant GM.xmlHttpRequest\n// @grant GM.setValue\n// @grant GM.getValue\n// @connect 127.0.0.1', (ASSETS/'gm.js').read_text())]:
        matches = ''.join(f'// @include http://{host}:{port}{prefix}/*\n' for host in ('127.0.0.1','localhost'))
        fixtures.append((name, f'{matches}// @run-at document-start\n{meta}\n// ==/UserScript==\n{source}'))
    pid, width, height, query = prepare_browser(ctx, fixtures, scripts, filtering, isolated, stress)
    if recovery and recovery != 'discard':
        total = recovery_pages(managed, json.loads(query('list')))
        ctx.event('budget', managed=managed, fixture_pages=total)
    ledger = PageLedger(ctx, total, isolated)

    owned = {address(n):n for n in range(1,total+1)}

    def targets():
        return [(owned[x['url']],x['id']) for x in page_targets(query) if x.get('url') in owned]

    ctx.defer('owned tabs',retire_pages,query,owned)
    ctx.event('expect', opener=opener, total=total, scripts=scripts, filtering=filtering, isolated=isolated, limited=stress)
    observed = 0
    for n in range(1,total+1):
        try:
            if n == 1:
                adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d',shlex.quote(address(1)),'-p',CHROME)
            else:
                evidence.wait_foreground(n-1)
                foreground = adb('shell','dumpsys activity activities | grep -i resumedactivity | head -4')
                if CHROME not in foreground or adb('shell','pidof','-s',CHROME)!=pid:
                    raise Blocked('Chrome no longer in foreground')
                adb('shell','input','tap',str(width//2),str(height//2))
            try:
                if n > 1:
                    evidence.check_click(n-1)
                timings = evidence.check(n,'initial',scripts,filtering)
                actual_opener = evidence.replies[n,'load','top'].get('hasOpener')
                if n > 1 and actual_opener is not (link_rel(opener, n-1) == 'opener'):
                    raise Failure(f'page {n} unexpected window.opener')
            except Failure:
                try:
                    snapshot = page_targets(query, 1)
                except (OSError, HTTPException, ValueError):
                    snapshot = None
                ctx.event('failure', page=n, clicks=evidence.counts[n-1,'click','top'],
                          **evidence.navigation_details(n,snapshot,owned),
                          **evidence.xhr_details(n,'initial'),
                          has_opener=evidence.replies.get((n,'load','top'),{}).get('hasOpener'),
                          runs=[evidence.replies.get((n,'load',k),{}).get('runs') for k in KINDS],
                          documents=[evidence.counts[n,'GET',k] for k in KINDS],
                          first=[evidence.replies.get((n,'load',k),{}).get('first') for k in KINDS],
                          gm_listener=evidence.replies.get((n,'load','top'),{}).get('ready')=='1',
                          received=[k for k in ('visible','control','admanager','value','xhr') if (n,'initial',k) in evidence.replies])
                raise
            if n in ledger.samples:
                with watch_frames(ctx.adb) as watcher:
                    out = watcher.communicate(input=f'{port} {prefix}/{n}/scriptlet-frame\n',timeout=7)[0]
                    if out.strip()!='nested':
                        raise Failure(f'page {n} OOPIF not observed')
                    observed += 1
            ledger.mark(n, 'pass', ms=timings, sampled=n in ledger.samples, has_opener=actual_opener)
            ctx.event('loaded',page=n,ms=timings,observed=observed,has_opener=actual_opener)
            if fault == 'interrupt' and n==2:
                raise KeyboardInterrupt
        except BaseException as exc:
            if ledger.rows[n-1]['status'] == 'uncovered':
                ledger.mark(n, 'cancelled' if isinstance(exc, KeyboardInterrupt) else
                            'blocked' if isinstance(exc, Blocked) else 'fail',
                            reason=type(exc).__name__, documents=[evidence.counts[n,'GET',k] for k in KINDS])
            raise
    ledger.verify()
    for source in range(1,total):
        evidence.check_click(source, wait=0)
    if switch or recovery:
        evidence.wait_foreground(total)
    tab_ids = targets()
    if sorted(n for n,_ in tab_ids)!=list(range(1,total+1)):
        raise Failure('tab ownership mismatch')
    if recovery == 'discard':
        # Observe, never force, Chrome's natural discard. A healthy return proves nothing here.
        from regression.runner import Uncovered
        old = evidence.replies[1,'load','top']['doc']
        query('activate/'+dict(tab_ids)[1])
        with evidence.changed:
            if not evidence.changed.wait_for(lambda: evidence.counts[1,'load','top'] > 1, 8):
                raise Uncovered('Chrome did not naturally reload this page')
            if not evidence.changed.wait_for(lambda: evidence.counts[1,'initial','visible'] > 1, 3):
                raise Failure('missing visible report after reload')
            visible = evidence.replies[1,'initial','visible']
            if visible['doc'] == old or not visible.get('discarded'):
                raise Uncovered('reload without discard evidence')
            if not evidence.changed.wait_for(lambda: all(evidence.counts[1,'initial',k] > 1
                    for k in ('admanager','control','value','xhr')), 8):
                raise Failure('incomplete discarded page')
            current = Evidence()
            for kind in KINDS:
                for stage in ('GET','load'):
                    key = (1,stage,kind)
                    if evidence.counts[key] != 2:
                        raise Failure('unexpected frame count on discard')
                    current.record(key, evidence.replies.get(key))
            for part in ('visible','admanager','control','value','xhr'):
                key = (1,'initial',part)
                if evidence.counts[key] != 2:
                    raise Failure('duplicate after discard')
                current.record(key, evidence.replies[key])
            for part in ('control','admanager','echo'):
                key = (1,visible['key'],part)
                current.counts[key] = evidence.counts[key]
            ctx.event('discard',page=1,ms=current.check(1,'initial',True,True,0))
        for n in range(2,total+1):
            evidence.check(n,'initial',scripts,filtering,wait=0)
        return
    if recovery:
        from regression.recovery import exercise
        def activate(n):
            target = dict(targets()).get(n)
            if not target or target != dict(tab_ids)[n]:
                raise Failure('lost test tab')
            query('activate/'+target)
        exercise(ctx, adb, CHROME, prefix, port, managed, recovery, activate, evidence)
    if switch:
        for n in (1,total-1):
            query('activate/'+dict(tab_ids)[n])
            for offset in (0,250,750,1500,4000):
                timing=evidence.check(n,'v1t'+str(offset),scripts,filtering)
                ctx.event('switched',page=n,offset=offset,ms=timing)
    for n in range(1,total+1):
        evidence.check(n,'initial',scripts,filtering,wait=0)
