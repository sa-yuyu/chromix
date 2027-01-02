"""Single writer for plans and results. Device work stays in the case context."""
import argparse
from contextlib import ExitStack, contextmanager
from dataclasses import asdict
import hashlib
import json
import os
from pathlib import Path
import fcntl
import re
import runpy
import signal
import subprocess as sp
import sys
import time
import uuid

from .plan import ROOT, SUITES, changed, discover, git, select

STABLE = 'com.android.chrome'
BETA = 'com.chrome.beta'


class Blocked(Exception):
    pass


class Failure(Exception):
    """Only constant messages and case-local counters, never raw adb output."""


class Uncovered(Exception):
    pass


def save(path, obj):
    temp = path.with_suffix('.partial')
    temp.write_text(json.dumps(obj, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
    temp.replace(path)


@contextmanager
def deadline(seconds):
    def expired(*_):
        raise TimeoutError
    old = signal.signal(signal.SIGALRM, expired)
    signal.setitimer(signal.ITIMER_REAL, seconds)
    try:
        yield
    finally:
        signal.setitimer(signal.ITIMER_REAL, 0)
        signal.signal(signal.SIGALRM, old)


class Context:
    def __init__(self, folder, options):
        self.folder, self.options = folder, options
        self.chrome_package = getattr(options, 'chrome_package', STABLE)
        self.case = None
        self.cleanups = []
        self.stack = ExitStack()

    def event(self, action, **data):
        entry = dict(case=self.case.id, monotonic=time.monotonic(), action=action, **data)
        with (self.folder / 'events.jsonl').open('a') as out:
            print(json.dumps(entry, ensure_ascii=False), file=out)

    def defer(self, name, func, *args):
        def clean():
            try:
                func(*args)
                result = 'pass'
            except BaseException as error:
                result = type(error).__name__
            self.cleanups.append(dict(case=self.case.id, resource=name, status=result))
            save(self.folder / 'cleanup.json', self.cleanups)
        self.stack.callback(clean)

    def command(self, *argv):
        # Child output can contain device identities or page data. Never persist it verbatim.
        with sp.Popen(argv, cwd=ROOT, stdout=sp.DEVNULL, stderr=sp.STDOUT, start_new_session=True) as proc:
            try:
                code = proc.wait()
            except BaseException:
                try:
                    os.killpg(proc.pid, signal.SIGINT)
                    proc.wait(timeout=12)
                except sp.TimeoutExpired:
                    os.killpg(proc.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                raise
        if code:
            raise Failure(f'child exited {code}')

    def tool(self, *args):
        self.command(sys.executable, '-B', 'tools/test', *args)

    def preflight(self):
        from test_cold_start import adb
        import device_adb
        try:
            self.adb = device_adb.discover_adb()
            module = 'io.github.sa_yuyu.chromix'
            def package(name):
                apks = [s.removeprefix('package:') for s in adb('shell', 'pm', 'path', name).splitlines()]
                if not apks:
                    raise Blocked('missing package')
                import shlex
                return [adb('shell', 'sha256sum', shlex.quote(p)).split()[0] for p in apks]
            sha = package(module)[0]
            if 'release' in self.case.requires:
                if not self.options.apk or hashlib.sha256(self.options.apk.read_bytes()).hexdigest() != sha:
                    raise Blocked('install the exact candidate APK first')
            elif 'debug' in self.case.requires:
                debug = ROOT / 'app/build/outputs/apk/debug/app-debug.apk'
                if not debug.exists() or hashlib.sha256(debug.read_bytes()).hexdigest() != sha:
                    raise Blocked('installed module differs from local Debug APK')
            if 'showing=true' in adb('shell', 'dumpsys window policy | grep showing='):
                raise Blocked('screen locked')
            self.chrome_version = None
            if 'dual_chrome' in self.case.tags:
                info = adb('shell', 'dumpsys', 'package', self.chrome_package)
                # An updated system app may also list its inactive factory APK.
                active = info.partition('Hidden system packages:')[0]
                versions = set(re.findall(r'(?m)^\s*versionName=(\d+(?:\.\d+){3})\s*$', active))
                if len(versions) != 1:
                    raise Blocked('missing or ambiguous installed Chrome version')
                self.chrome_version = versions.pop()
            self.event('device', model=device_adb.TEST_MODEL, chrome_package=self.chrome_package,
                       chrome_version=self.chrome_version, chrome=package(self.chrome_package),
                       module=sha, abi=adb('shell', 'getprop ro.product.cpu.abi'))
        except (RuntimeError, OSError, sp.SubprocessError, KeyError, IndexError) as exc:
            raise Blocked('device preflight failed') from exc


def run_plan(selected, options, folder, invoke=None):
    def cancel(*_):
        signal.signal(signal.SIGTERM, signal.SIG_IGN)
        raise KeyboardInterrupt
    previous = signal.signal(signal.SIGTERM, cancel)
    try:
        return _run_plan(selected, options, folder, invoke)
    finally:
        signal.signal(signal.SIGTERM, previous)


def _run_plan(selected, options, folder, invoke):
    folder.mkdir(parents=True, exist_ok=False)
    plan = [dict(**asdict(c), reason=r) for c, r in selected]
    ctx = Context(folder, options)
    save(folder / 'plan.json', dict(run=folder.name, commit=git('rev-parse', 'HEAD').strip(),
                                   dirty=bool(git('status', '--porcelain')), cases=plan,
                                   chrome_package=ctx.chrome_package))
    rows = {c.id: dict(status='uncovered', detail='not started') for c, _ in selected}
    if not selected or len(rows) != len(selected):
        raise ValueError('empty or duplicate plan')
    save(folder / 'cleanup.json', [])
    save(folder / 'summary.json', rows)
    for c, _ in selected:
        ctx.case = c
        if any(rows[dep]['status'] != 'pass' for dep in c.depends):
            rows[c.id]['detail'] = 'dependency did not pass'
            continue
        started = time.monotonic()
        ctx.event('start', attempt=1)
        print('RUN', c.id, flush=True)
        status, detail = 'pass', ''
        try:
            with deadline(c.timeout):
                if 'device' in c.requires:
                    ctx.preflight()
                if invoke:
                    invoke(ctx)
                else:
                    runpy.run_path(str(SUITES / c.source))[c.function](ctx)
        except KeyboardInterrupt:
            status, detail = 'cancelled', 'interrupted'
        except (Blocked, Uncovered, Failure) as error:
            status = {Blocked: 'blocked', Uncovered: 'uncovered', Failure: 'fail'}[type(error)]
            detail = str(error)
        except BaseException as error:
            status, detail = 'fail', type(error).__name__
        finally:
            ctx.stack.close()
        dirty = any(x['status'] != 'pass' for x in ctx.cleanups)
        if dirty:
            detail += ' cleanup failed'
            if status == 'pass':
                status = 'fail'
        rows[c.id] = dict(status=status, detail=detail, seconds=round(time.monotonic()-started, 3))
        ctx.event('end', **rows[c.id])
        print(c.id, status, detail, flush=True)
        save(folder / 'summary.json', rows)
        if status == 'fail' and c.requires:
            print('Retained failure; see events.jsonl for the last completed stage', flush=True)
        if dirty or status in ('cancelled', 'blocked') or ('device' not in c.requires and status != 'pass'):
            break
    save(folder / 'summary.json', rows)
    # Keep the on-disk evidence and the CLI outcome consistent even if a case
    # returned early without checking its final samples.
    if all(key.startswith('tabs.recovery.') for key in rows) and (folder / 'events.jsonl').exists():
        from .recovery_report import report as replay
        audit = replay(folder)
        save(folder / 'recovery.json', audit)
        for key, record in audit['cases'].items():
            if record['status'] != rows[key]['status']:
                rows[key].update(status='fail', detail='incomplete or contradictory recovery evidence')
        save(folder / 'summary.json', rows)
    passed = sum(row['status'] == 'pass' for row in rows.values())
    report = [f'# {passed}/{len(rows)} passed', '']
    for key, row in rows.items():
        report.append(f"- {key}: {row['status']} {row['detail']}")
        if row['status'] != 'pass':
            target = f' --chrome-package {ctx.chrome_package}' if ctx.chrome_package != STABLE else ''
            report.append(f'  - `python3 tools/test case {key}{target}`')
    (folder / 'report.md').write_text('\n'.join(report)+'\n')
    print(report[0], folder.relative_to(ROOT) if folder.is_relative_to(ROOT) else folder)
    return 0 if passed == len(rows) else 1


COMMANDS = ('plan', 'case', 'suite', 'check', 'regression', 'stress', 'verify-release')


def main(argv):
    parser = argparse.ArgumentParser(prog='tools/test')
    parser.add_argument('mode', choices=COMMANDS)
    parser.add_argument('target', nargs='?')
    parser.add_argument('--changed', action='store_true')
    parser.add_argument('--base', default='HEAD')
    parser.add_argument('--dry-run', action='store_true')
    parser.add_argument('--chrome-package', choices=(STABLE, BETA), default=STABLE,
                        help='Android browser package (Beta requires dual_chrome cases)')
    parser.add_argument('--tag')
    parser.add_argument('--apk', type=Path)
    parser.add_argument('--evidence', type=Path)
    parser.add_argument('--boundary', action='store_true')
    args = parser.parse_args(argv)
    if args.mode in ('case', 'suite', 'stress') and not args.target:
        parser.error('missing target')
    if args.mode not in ('case', 'suite', 'stress') and args.target:
        parser.error('unexpected target')
    if (args.tag or args.changed) and args.mode not in ('plan', 'check') or args.changed and args.tag:
        parser.error('choose one selector on plan or check')
    if args.mode == 'stress':
        if args.target != 'tabs':
            parser.error('unknown stress scenario')
        args.tag = 'boundary' if args.boundary else 'stress'
    elif args.boundary:
        parser.error('--boundary requires stress tabs')
    if args.evidence and args.mode != 'verify-release':
        parser.error('--evidence requires verify-release')
    if args.mode == 'verify-release':
        if not args.apk or not args.apk.is_file():
            parser.error('provide --apk')
        args.tag = 'release-only'
    try:
        catalog = discover()
        selected = select(catalog, args.mode, args.target, changed(args.base) if args.changed else None, args.tag)
    except (SyntaxError, ValueError, OSError, sp.SubprocessError) as error:
        parser.error(str(error))
    if args.chrome_package == BETA and any('dual_chrome' not in c.tags for c, _ in selected):
        parser.error('Chrome Beta requires every selected case to have the dual_chrome tag')
    if args.mode == 'plan' or args.dry_run:
        if args.chrome_package != STABLE:
            print('Chrome package', args.chrome_package)
        for c, reason in selected:
            print(c.id, c.name, c.timeout, ','.join(c.requires) or 'offline', ','.join(reason))
        return 0
    if not __debug__:
        parser.error('optimized Python disables test assertions')
    folder = ROOT / 'build/reports/regression' / uuid.uuid4().hex
    if not any('device' in c.requires for c, _ in selected):
        return run_plan(selected, args, folder)
    folder.parent.mkdir(parents=True, exist_ok=True)
    with (folder.parent / '.device.lock').open('a') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            parser.error('another regression is using the device')
        return run_plan(selected, args, folder)
