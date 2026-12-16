"""Compare a full phase3 run with the legacy adblock self-test, by ID."""
import argparse
import json
from pathlib import Path

from regression.plan import ROOT
from regression.script_evidence import compare


def compare_filters(entries, legacy, summary, events, cleanup):
    rows = compare(entries, legacy, summary, events)
    external = rows.pop('external')
    if external['current'] != 'missing' or external['baseline'] == 'duplicate':
        raise ValueError('unexpected external evidence')
    if not rows or any(entry['coverage'] != 'device_checked' for entry in entries
                       if entry['id'] != 'external'):
        raise ValueError('incomplete filter migration inventory')
    if any(item['status'] != 'pass' for item in cleanup):
        raise ValueError('filter cleanup failed')
    cleaned = {item['case'] for item in cleanup}
    for entry in entries:
        key = entry['id']
        if key not in rows:
            continue
        cases = {entry['target'], *entry.get('related', [])}
        if not cases <= cleaned or any(summary.get(case, {}).get('status') != 'pass' for case in cases):
            rows[key].update(current='incomplete run', matched=False)
    for entry in entries:
        if any(not rows[other]['matched'] for other in entry.get('requiresEvidence', [])):
            rows[entry['id']].update(current='missing supporting evidence', matched=False)
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('legacy', type=Path)
    parser.add_argument('run', type=Path)
    args = parser.parse_args()
    inventory = json.loads((ROOT/'tools/fixtures/legacy-cases.json').read_text())['adblock']
    rows = compare_filters(inventory, json.loads(args.legacy.read_text()),
                           json.loads((args.run/'summary.json').read_text()),
                           [json.loads(line) for line in (args.run/'events.jsonl').read_text().splitlines()],
                           json.loads((args.run/'cleanup.json').read_text()))
    (args.run/'filter-comparison.json').write_text(json.dumps(rows, indent=2)+'\n')
    print('matched', sum(row['matched'] for row in rows.values()), 'of', len(rows), '(external excluded)')
    for key, row in rows.items():
        if not row['matched']:
            print(key, row['baseline'], row['current'])
    return int(not all(row['matched'] for row in rows.values()))


if __name__ == '__main__':
    raise SystemExit(main())
