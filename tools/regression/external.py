"""Check same-run evidence for the two former manual scopes."""
from collections import defaultdict
import json

from regression.runner import Failure


def check_bundle(ctx):
    evidence = defaultdict(list)
    for line in (ctx.folder/'events.jsonl').read_text().splitlines():
        row = json.loads(line)
        if row['case'] in ctx.case.depends:
            evidence[row['case']].append(row)
    builds = set()
    for key in ctx.case.depends:
        rows = evidence[key]
        if not rows or rows[-1]['action'] != 'end' or rows[-1]['status'] != 'pass':
            raise Failure('missing successful child: '+key)
        devices = [r for r in rows if r['action'] == 'device']
        if len(devices) != 1:
            raise Failure('missing or repeated device evidence: '+key)
        device = devices[0]
        builds.add((device['module'],tuple(device['chrome'])))
        actions = {r['action'] for r in rows}
        if key.startswith('scripts.compat.'):
            required = {'compatibility'}
        elif key == 'gm.boundary.permissions':
            required = {'permission_matrix'}
        elif key.startswith('gm.boundary.'):
            required = {'boundary'}
            if key == 'gm.boundary.profile':
                required.add('private_tab_guard')
        elif key == 'adblock.subscriptions.lifecycle':
            required = {'subscription','subscription_records'}
        elif key == 'adblock.external.live':
            required = {'live_subscription'}
        elif key in ('adblock.frames.filter','adblock.external.workers','adblock.external.disabled'):
            required = {'filter_frame','filter_targets'}
        else:
            required = {'external_filter'}
            if key == 'adblock.external.public':
                required.add('public_records')
        if not required <= actions:
            raise Failure('incomplete evidence: '+key)
    if len(builds) != 1:
        raise Failure('browser or module changed during suite')
    ctx.event('external_bundle', children=len(evidence))
