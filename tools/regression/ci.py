"""Only aggregate counts are allowed in the CI job summary."""
from collections import Counter
import json
import os
from pathlib import Path

from regression.plan import ROOT, discover, select


def summary():
    catalog = discover()
    from regression.recovery_report import EXPECTED
    if {key for key,c in catalog.items() if 'recovery' in c.tags} != EXPECTED.keys():
        raise ValueError('incomplete or unexpected recovery matrix')
    cases = [c for c, _ in select(catalog, 'regression')]
    inventory = json.loads((ROOT / 'tools/fixtures/legacy-cases.json').read_text())
    counts = Counter('device' if 'device' in c.requires else 'offline' for c in cases)
    pending = sum(row['state'] != 'verified' for group in inventory.values() for row in group)
    return (f'### Chromix regression plan\n\n{len(cases)} required cases: '
            f'{counts["offline"]} offline, {counts["device"]} device. '
            f'{len(catalog)-len(cases)} opt-in cases. {pending} legacy comparisons pending.\n\n'
            'Discovery and inventory checked. Device cases were not run by this step.\n')


if __name__ == '__main__':
    text = summary()
    if os.getenv('GITHUB_STEP_SUMMARY'):
        with Path(os.environ['GITHUB_STEP_SUMMARY']).open('a') as out:
            out.write(text)
    else:
        print(text)
