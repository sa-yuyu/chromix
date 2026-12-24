"""Offline replay of one recovery run. Never merge successful samples from different runs."""
import argparse
from collections import Counter, defaultdict
import json
from pathlib import Path

from regression.recovery import State, validate
from regression.runner import Failure, Uncovered, save


MODES = ('healthy', 'script', 'filter', 'both')
EXPECTED = {f'tabs.recovery.{mode}_{count}': (mode, count)
            for count in (31, 32, 33) for mode in MODES}
SAMPLES = [(page, ms) for page in (1, 2) for ms in (0, 250, 750, 1500, 4000)]


def connections(events, mode, count):
    for page in (1, 2):
        steps = [e for e in events if e['action'] == 'connection' and e['page'] == page]
        expected = ['baseline'] + ([] if mode == 'healthy' else ['closed']) + ['hidden', 'visible']
        if [e['stage'] for e in steps] != expected:
            return False
        for e in steps:
            state = State(*(e[k] for k in ('scripts','filters','hidden','script','filter')))
            try:
                state.require(count, e['stage'] != 'visible')
                if e['stage'] == 'baseline':
                    before = state
                    validate(before, state, 'healthy', 'baseline')
                else:
                    validate(before, state, mode, e['stage'])
            except (Failure, Uncovered):
                return False
    return True


def summarize(key, events, result, cleanup):
    mode, count = EXPECTED[key]
    grouped = defaultdict(list)
    for e in events:
        if e['action'] in ('resources', 'return'):
            grouped[e['action'], e['page'], e['offset']].append(e)
    samples = []
    for page, offset in SAMPLES:
        reports = grouped['resources',page,offset]
        outcomes = grouped['return',page,offset]
        if len(reports) != 1 or len(outcomes) != 1:
            continue
        row = reports[0]
        resources = row['resources']
        samples.append(dict(page=page, offset=offset, original=row['same_document'] is True,
                            control=resources['control'] == [1,1,'load'],
                            blocked=resources['admanager'] == [0,0,'error'],
                            ad_get=resources['admanager'][0],
                            gm=row['xhr'] is True and row['echo'] == 1 and row.get('xhr_outcome','load') == 'load',
                            xhr_outcome=row.get('xhr_outcome'), xhr_ms=row.get('xhr_ms'), echo=row['echo'],
                            returned=outcomes[0]['status'] == 'pass'))
    ends = [e['status'] for e in events if e['action'] == 'end']
    valid = len(samples) == len(SAMPLES) and len(grouped) == 2*len(SAMPLES)
    checks = dict(samples_complete=valid, connections=connections(events,mode,count),
                  lifecycle=sum(e['action']=='start' for e in events)==1 and ends == [result],
                  cleanup=bool(cleanup) and all(e['status']=='pass' for e in cleanup))
    good = all(all(s[k] for k in ('original','control','blocked','gm','returned')) for s in samples)
    status = result if result != 'pass' or (all(checks.values()) and good) else 'fail'
    return dict(status=status, recorded=result, checks=checks, planned=len(SAMPLES),
                received=len(samples), original=sum(s['original'] for s in samples),
                gm_ok=sum(s['gm'] for s in samples), ad_get=sum(s['ad_get'] for s in samples),
                samples=samples)


def report(folder):
    def read(name):
        return json.loads((folder/name).read_text())
    plan = read('plan.json')
    keys = [c['id'] for c in plan['cases']]
    summary = read('summary.json')
    if (not keys or len(keys) != len(set(keys)) or not set(keys) <= EXPECTED.keys()
            or set(keys) != set(summary) or plan['run'] != folder.name):
        raise ValueError('expected a recovery-only plan with unique matching summary entries')
    events, cleanup = defaultdict(list), defaultdict(list)
    for e in read('cleanup.json'):
        cleanup[e['case']].append(e)
    with (folder/'events.jsonl').open() as stream:
        for line in stream:
            e = json.loads(line)
            events[e['case']].append(e)
    if (events.keys() | cleanup.keys()) - set(keys):
        raise ValueError('unplanned evidence')
    cases = {key:summarize(key, events[key], summary[key]['status'], cleanup[key]) for key in keys}
    counts = Counter(row['status'] for row in cases.values())
    return dict(run=plan['run'], commit=plan['commit'], planned=len(keys), counts=dict(counts),
                omitted=sorted(EXPECTED.keys()-set(keys)), cases=cases)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder',type=Path)
    args = parser.parse_args()
    try:
        data = report(args.folder)
    except (KeyError, ValueError, TypeError, OSError) as error:
        parser.error('invalid or incomplete report: '+type(error).__name__)
    save(args.folder/'recovery.json', data)
    for key, row in data['cases'].items():
        print(key, row['status'], 'samples', row['received'], 'GM OK', row['gm_ok'], 'ad GET', row['ad_get'])
    print('omitted',len(data['omitted']))
    return int(bool(data['omitted']) or data['counts'].get('pass',0) != len(EXPECTED))


if __name__ == '__main__':
    raise SystemExit(main())
