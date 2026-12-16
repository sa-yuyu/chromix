"""Do not silently lose cases during the transition away from on-device tests."""
import json
import re

from regression.plan import ROOT, case, discover
from regression.runner import Failure, save


@case(id='host.migration.inventory', name='Verify self-test migration inventory',
      tags=['offline'], requires=[], timeout=20)
def test_inventory(ctx):
    catalog = discover()
    inventory = json.loads((ROOT / 'tools/fixtures/legacy-cases.json').read_text())
    audit = []
    package = ROOT / 'app/src/main/java/io/github/chromix'
    for suite, path in [('scripts', 'script/ScriptSelfTest.java'), ('adblock', 'adblock/AdBlockSelfTest.java')]:
        original = (package / path).read_text()
        expected = re.findall(r'\{"(\w+)", "[^"\n]+", Group\.(\w+)', original)
        entries = inventory[suite]
        actual = [(c['id'],c['group'].upper()) for c in entries]
        if not actual or sorted(expected) != sorted(actual) or len(set(actual)) != len(actual):
            raise Failure('missing or duplicate inventory entry: ' + suite)
        for c in entries:
            if c['reference'] not in catalog or c['state'] not in ('pending','verified'):
                raise Failure('invalid legacy reference or state')
            if suite == 'scripts':
                if c.get('coverage') not in ('device_checked', 'manual_scope'):
                    raise Failure('missing script coverage classification')
                if c['coverage'] == 'device_checked' and (c['target'] not in catalog
                        or 'phase2' not in catalog[c['target']].tags or c['target']==c['reference']):
                    raise Failure('missing independent script replacement: '+c['id'])
            if suite == 'adblock' and c.get('coverage') not in ('device_checked', 'partial', 'uncovered'):
                raise Failure('unclassified filter migration')
            if suite == 'adblock' and c['coverage'] == 'device_checked' and (c['target'] not in catalog
                    or 'phase3' not in catalog[c['target']].tags or c['target'] == c['reference']):
                raise Failure('missing independent filter replacement: '+c['id'])
            if c['id'] == 'external':
                tag = 'external_scripts' if suite == 'scripts' else 'external_filter'
                selected = {key for key, spec in catalog.items() if tag in spec.tags}
                related = c.get('related', [])
                if not selected or selected != set(related) or len(selected) != len(related):
                    raise Failure('incomplete external mapping: ' + suite)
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
