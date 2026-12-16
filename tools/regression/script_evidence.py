"""Compare a completed computer-side script run with the old per-ID report."""
import argparse
from collections import defaultdict
import json
from pathlib import Path

from regression.plan import ROOT


def compare(entries, legacy, summary, events):
    old, new = defaultdict(list), defaultdict(list)
    for row in legacy['results']:
        old[row['id']].append(row['status'])
    for row in events:
        if row.get('action') in ('execution', 'download_files'):
            new[row['legacy']].append(row)
    ids = [c['id'] for c in entries]
    if len(set(ids)) != len(ids) or set(ids) != set(old) or set(new) - set(ids):
        raise ValueError('inventory and reported IDs differ')
    result = {}
    for entry in entries:
        key, target = entry['id'], entry['target']
        rows = new[key]
        good = (len(rows) == 1 and rows[0]['case'] == target and rows[0]['ok'] is True
                and rows[0].get('count', 1) == 1 and summary.get(target, {}).get('status') == 'pass')
        result[key] = dict(target=target, baseline=old[key][0] if len(old[key]) == 1 else 'duplicate',
                           current='pass' if good else 'missing' if not rows else 'fail',
                           matched=bool(good and old[key] == ['passed']))
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('legacy', type=Path)
    parser.add_argument('run', type=Path)
    args = parser.parse_args()
    inventory = json.loads((ROOT/'tools/fixtures/legacy-cases.json').read_text())['scripts']
    summary = json.loads((args.run/'summary.json').read_text())
    events = [json.loads(line) for line in (args.run/'events.jsonl').read_text().splitlines()]
    rows = compare(inventory, json.loads(args.legacy.read_text()), summary, events)
    (args.run/'script-comparison.json').write_text(json.dumps(rows, indent=2)+'\n')
    print('matched', sum(row['matched'] for row in rows.values()), 'of', len(rows))
    for key,row in rows.items():
        if not row['matched']:
            print(key, row['baseline'], row['current'])
    return int(not all(row['matched'] for row in rows.values()))


if __name__ == '__main__':
    raise SystemExit(main())
