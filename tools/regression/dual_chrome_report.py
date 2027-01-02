"""Check a complete Stable and Beta dual_chrome report pair offline."""
import argparse
import json
from pathlib import Path
import re
import sys

from device_adb import TEST_MODEL
from regression.filter_lifecycle import DOCS, verify_bridge
from regression.filter_matrix import ROLES
from regression.plan import discover, select
from regression.runner import BETA, STABLE, Failure


def unique(fields):
    row = dict(fields)
    if len(row) != len(fields):
        raise Failure('duplicate JSON key')
    return row


def resources(key):
    required = {'chrome', 'forward', 'listener', 'reverse'}
    if key == 'scripts.documents.churn':
        return required | {'site', 'execution page', 'churn'}
    required.add('server')
    if key.startswith('scripts.compat.'):
        kind = key.split('.')[-1]
        if kind == 'values_independent':
            required.add('unrelated')
        return required | {'owned tabs', 'value_navigation' if kind.startswith('values_') else kind}
    required.add('chrome flags')
    if key.startswith('adblock.frames.') or key in ('adblock.external.workers', 'adblock.external.disabled'):
        return required | {'owned filter tab', 'marker'}
    if key.startswith('adblock.lifecycle.'):
        return required | {'owned frame tab', 'cleanup evidence'}
    if key == 'scripts.documents.late_frames':
        return required | {'late content tab', 'late content'}
    raise Failure('missing cleanup expectations')


def check_case(key, events, package):
    restart = key == 'scripts.compat.restart'
    actions = [e['action'] for e in events]
    expected = ['start', 'device', 'devtools']
    if restart:
        expected.extend(['devtools', 'compatibility'])
    expected.append('end')
    if ([a for a in actions if a in expected] != expected or actions[-1] != 'end'
            or actions[0] != 'start' or type(events[0]['attempt']) is not int or events[0]['attempt'] != 1
            or events[-1]['status'] != 'pass' or 'lifecycle_error' in actions):
        raise Failure(f'{key} incomplete or failed event sequence')
    if restart and events[actions.index('compatibility')]['restarted'] is not True:
        raise Failure(f'{key} missing restart confirmation')
    device = events[actions.index('device')]
    version, module, apks = device['chrome_version'], device['module'], device['chrome']
    if (device['model'] != TEST_MODEL or device['abi'] != 'arm64-v8a'
            or device['chrome_package'] != package or not re.fullmatch(r'[0-9]+(?:\.[0-9]+){3}', version)
            or not isinstance(apks, list) or not apks or len(set(apks)) != len(apks)
            or not all(re.fullmatch('[a-f0-9]{64}', sha) for sha in [module, *apks])):
        raise Failure(f'{key} invalid device or APK evidence')
    for e in events:
        if e['action'] == 'devtools' and (e['package'] != package or e['version'] != version
                                         or e['socket'] not in ('pid', 'default')):
            raise Failure(f'{key} DevTools mismatch')
    return module, version, sorted(apks)


def matches(row, **expected):
    return all(type(row[k]) is type(v) and row[k] == v for k, v in expected.items())


def lifecycle(events, enabled):
    steps = ('initial', 'round_1', 'detached_1', 'round_2', 'detached_2', 'post_churn')
    evidence = [e for e in events if e['action'] in ('devtools', 'frame_session', 'lifecycle', 'released')
                or (e['action'] == 'execution' and e['legacy'] in ('native_bridge', 'cleanup'))]
    expected = ['devtools'] + ['frame_session'] * len(steps) + ['lifecycle', 'released']
    if enabled:
        expected.extend(['execution', 'execution'])
    if [e['action'] for e in evidence] != expected:
        raise Failure('incomplete lifecycle or release sequence')
    sessions = evidence[1:1 + len(steps)]
    row, release, *checks = evidence[1 + len(steps):]
    if tuple(e['step'] for e in sessions) != steps:
        raise Failure('incomplete frame sessions')
    initial = re.fullmatch(r'live:([0-9]+):1:([1-9][0-9]*):0:0:0' if enabled else r'absent:([0-9]+)',
                           sessions[0]['state'])
    if not initial:
        raise Failure('invalid initial frame state')
    for session in sessions:
        attached = 2 if session['step'].startswith('round_') else 0
        state = f'live:{initial[1]}:1:{initial[2]}:{attached}:0:0' if enabled else initial[0]
        if session['state'] != state:
            raise Failure('frame connection changed or failed to detach')

    if release['state'] != ('released:' if enabled else 'absent:') + initial[1]:
        raise Failure('frame release mismatch')
    if enabled and (row['active'] is not True or row['health'] != 'OK'
                    or [e['legacy'] for e in checks] != ['native_bridge', 'cleanup']
                    or any(not matches(e, ok=True, count=1) for e in checks)):
        raise Failure('missing native bridge or cleanup confirmation')
    delta, ready = row['delta'], row['page_ready']
    fields = ('inherited', 'pageSeeded', 'pageSkipped')
    if (type(ready) is not bool or any(type(delta[k]) is not int or delta[k] < 0 for k in fields)
            or row['counts'] != [[int(enabled)] * 2] * len(DOCS)
            or any(type(n) is not int for pair in row['counts'] for n in pair)):
        raise Failure('invalid bridge counters or scriptlet counts')
    verify_bridge(delta, enabled, ready)
    status = ('Page ready' if ready else 'Page unavailable') if enabled else 'off=absent'
    return status + ' ' + ' '.join(f'{k}={delta[k]}' for k in fields)


def filter_frames(events, mode, *, workers=False, filtering=True):
    evidence = [e for e in events if e['action'] in ('devtools', 'filter_frame', 'filter_targets')]
    if [e['action'] for e in evidence] != ['devtools'] + ['filter_frame'] * len(ROLES) + ['filter_targets']:
        raise Failure('incomplete filter frame sequence')
    target = evidence[-1]
    frames = {e['role']: e for e in evidence[1:-1]}
    if not matches(target, mode=mode, scripts=False, filtering=filtering, oopif=2) or frames.keys() != set(ROLES):
        raise Failure('filter mode or frame roles mismatch')
    retained = int(not filtering)
    for role, row in frames.items():
        early_required = mode == 'normal' or role in ('top', 'same')
        if (not matches(row, loads=1, reports=1, control_get=1, allow_get=1,
                        ad_get=retained, ad_executions=retained, rewrite_get=1, track=retained, rewrite_ok=True)
                or ((workers or role == 'top') and not matches(row, worker_get=1, worker_track=retained, worker_ok=True))
                or type(row['early']) is not bool or (early_required and row['early'] != filtering)):
            raise Failure(f'{mode} {role} filtering or early scriptlet mismatch')
    return f"{mode} early cross={frames['cross']['early']} nested={frames['nested']['early']}"


def report(folder, package, expected):
    def read(name):
        return json.loads((folder / name).read_text(encoding='utf-8'), object_pairs_hook=unique)

    plan = read('plan.json')
    keys = [case['id'] for case in plan['cases']]
    if (plan['run'] != folder.name or plan['chrome_package'] != package
            or len(keys) != len(expected) or set(keys) != expected):
        raise Failure('wrong run, package or case selection')
    summary = read('summary.json')
    if not isinstance(summary, dict) or summary.keys() != expected:
        raise Failure('summary does not match selection')
    cleaned = {key: set() for key in expected}
    cleanup = read('cleanup.json')
    for row in cleanup:
        seen = cleaned[row['case']]
        name = row['resource']
        if row['status'] != 'pass' or not isinstance(name, str) or not name.strip() or name in seen:
            raise Failure('failed or duplicate cleanup')
        seen.add(name)

    events = {key: [] for key in expected}
    with (folder / 'events.jsonl').open(encoding='utf-8') as stream:
        for line in stream:
            event = json.loads(line, object_pairs_hook=unique)
            events[event['case']].append(event)
    identity = None
    for key in sorted(expected):
        if summary[key]['status'] != 'pass' or not resources(key) <= cleaned[key]:
            raise Failure(f'{key} did not pass or lacks cleanup')
        current = check_case(key, events[key], package)
        if identity and identity != current:
            raise Failure(f'{key} inconsistent browser or module build')
        identity = current
    connections = sum(e['action'] == 'devtools' for rows in events.values() for e in rows)
    module, version, _ = identity
    native = lifecycle(events['adblock.lifecycle.frames'], True)
    disabled = lifecycle(events['adblock.lifecycle.disabled'], False)
    filter_frames(events['adblock.external.workers'], 'normal', workers=True)
    filter_frames(events['adblock.external.disabled'], 'normal', workers=True, filtering=False)
    normal = filter_frames(events['adblock.frames.filter'], 'normal')
    degraded = filter_frames(events['adblock.frames.degraded'], 'degraded')
    return module, (f'{package} {version}  {len(keys)} passed, {connections} connections, {len(cleanup)} cleanups'
                    f'  on=released {native}  {disabled}  {normal}  {degraded}')


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('stable', type=Path)
    parser.add_argument('beta', type=Path)
    args = parser.parse_args(argv)
    stage = 'dual_chrome'
    try:
        expected = {case.id for case, _ in select(discover(), 'check', tag='dual_chrome')}
        stage = STABLE
        module, stable = report(args.stable, STABLE, expected)
        stage = BETA
        other, beta = report(args.beta, BETA, expected)
        if module != other:
            raise Failure('module digest differs between runs')
    except Failure as error:
        print(stage, error, file=sys.stderr)
        return 1
    except (OSError, ValueError, TypeError, KeyError, SyntaxError, RecursionError):
        print(stage, 'missing or malformed evidence', file=sys.stderr)
        return 1
    print(stable, beta, sep='\n')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
