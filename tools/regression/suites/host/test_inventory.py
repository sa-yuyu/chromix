"""Preserve the original self-test inventory independently of the Android sources."""
import hashlib
import json

from regression.plan import ROOT, case, discover
from regression.runner import Failure, save


@case(id='host.migration.inventory', name='Verify self-test migration inventory',
      tags=['offline'], requires=[], timeout=20)
def test_inventory(ctx):
    catalog = discover()
    inventory = json.loads((ROOT / 'tools/fixtures/legacy-cases.json').read_text())
    audit = []
    # Freeze the ID/group pairs from 8765b7d independently of the mapping file.
    expected = {
        'scripts': 'c0d9a789283630807b5c25c3f7b1b84b2370bf53112feb359984880adbb0733f',
        'adblock': '4c429588a96f52e44bd222c21f2290b4a2bf4d7ad8f35625dd2e99195cff5c4e',
    }
    if inventory.keys() != expected.keys():
        raise Failure('missing or unexpected suite')
    for suite, digest in expected.items():
        entries = inventory[suite]
        actual = [(c['id'],c['group'].upper()) for c in entries]
        # tabdata belonged to the retired Chromix-only tab store. Account for
        # its historical ID without mapping a removed feature to a passing case.
        if suite == 'scripts':
            actual.append(('tabdata', 'STORAGE_NET'))
        if not actual or hashlib.sha256(json.dumps(sorted(actual)).encode()).hexdigest() != digest or len(set(actual)) != len(actual):
            raise Failure('missing or duplicate inventory entry: ' + suite)
        for c in entries:
            if c['state'] not in ('pending','verified'):
                raise Failure('invalid migration state')
            if suite == 'scripts':
                if c.get('coverage') not in ('device_checked', 'manual_scope'):
                    raise Failure('missing script coverage classification')
                if c['coverage'] == 'device_checked' and (c['target'] not in catalog
                        or 'phase2' not in catalog[c['target']].tags):
                    raise Failure('missing independent script replacement: '+c['id'])
            if suite == 'adblock' and c.get('coverage') not in ('device_checked', 'partial', 'uncovered'):
                raise Failure('unclassified filter migration')
            if suite == 'adblock' and c['coverage'] == 'device_checked' and (c['target'] not in catalog
                    or 'phase3' not in catalog[c['target']].tags):
                raise Failure('missing independent filter replacement: '+c['id'])
            if c['id'] == 'external':
                tag = 'external_scripts' if suite == 'scripts' else 'external_filter'
                selected = {key for key, spec in catalog.items() if tag in spec.tags}
                related = c.get('related', [])
                if not selected or selected != set(related) or len(selected) != len(related):
                    raise Failure('incomplete external mapping: ' + suite)
                bundle = catalog.get(c['target'])
                if not bundle or set(bundle.depends) != selected or len(bundle.depends) != len(selected):
                    raise Failure('external dependencies differ from inventory: ' + suite)
                if any('external' not in catalog[key].tags for key in selected):
                    raise Failure('missing combined external tag: ' + suite)
                if c.get('remaining') and (c['state'] == 'verified' or c['coverage'] == 'device_checked'):
                    raise Failure('unfinished external scope marked complete: ' + suite)
            if any(x not in catalog or 'comparison' in catalog[x].tags for x in c.get('related', [])):
                raise Failure('missing related comparison')
            audit.append(dict(suite=suite,id=c['id'],target=c['target'],registered=c['target'] in catalog,
                              coverage=c['coverage'],state=c['state'],related=c.get('related', []),
                              remaining=c.get('remaining', [])))
            if c['state'] == 'verified' and (c['target'] not in catalog or
                    'comparison' in catalog[c['target']].tags or not c.get('evidence')):
                raise Failure('unknown replacement')
        ctx.event('inventory', suite=suite, count=len(entries),
                  pending=sum(c['state']=='pending' for c in entries))
    save(ctx.folder / 'migration.json', audit)
