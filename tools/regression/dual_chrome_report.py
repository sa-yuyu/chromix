"""Check a complete Stable and Beta dual_chrome report pair offline."""
import argparse
import json
from pathlib import Path
import re
import sys

from device_adb import TEST_MODEL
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
    if key.startswith('adblock.frames.'):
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
    return module, f'{package} {version}  {len(keys)} passed, {connections} connections, {len(cleanup)} cleanups'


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
