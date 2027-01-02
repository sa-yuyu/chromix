"""Offline report checks with synthetic Stable and Beta runs."""
from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from device_adb import TEST_MODEL
from regression import dual_chrome_report as audit
from regression.filter_lifecycle import DOCS
from regression.filter_matrix import ROLES
from regression.plan import discover, select
from regression.runner import BETA, STABLE, save


class DualChromeReportTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.catalog = discover()
        cls.keys = [c.id for c, _ in select(cls.catalog, 'check', tag='dual_chrome')]

    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.stable, self.beta = Path(temp.name) / 'stable', Path(temp.name) / 'beta'
        self.stable.mkdir()
        self.beta.mkdir()
        self.write(self.stable, STABLE, '1.2.3.4')
        self.write(self.beta, BETA, '5.6.7.8')

    def write(self, folder, package, version):
        self.plan = dict(run=folder.name, chrome_package=package, cases=[dict(id=k) for k in self.keys])
        self.summary = {k: dict(status='pass') for k in self.keys}
        self.cleanup = [dict(case=k, resource=r, status='pass')
                        for k in self.keys for r in sorted(audit.resources(k))]
        self.events = []
        for key in self.keys:
            self.events.append(dict(case=key, action='start', attempt=1))
            self.events.append(dict(case=key, action='device', model=TEST_MODEL, abi='arm64-v8a',
                                    chrome_package=package, chrome_version=version,
                                    chrome=['a' * 64 if package == STABLE else 'b' * 64], module='c' * 64))
            connection = dict(case=key, action='devtools', package=package, version=version, socket='default')
            self.events.append(connection)
            if key == 'scripts.compat.restart':
                self.events.append(dict(connection, socket='pid'))
                self.events.append(dict(case=key, action='compatibility', restarted=True))
            if key.startswith('adblock.lifecycle.'):
                enabled = key == 'adblock.lifecycle.frames'
                count = (5 if package == STABLE else 9) if enabled else 0
                for step in ('initial', 'round_1', 'detached_1', 'round_2', 'detached_2', 'post_churn'):
                    attached = 2 if step.startswith('round') else 0
                    state = f'live:3:1:234:{attached}:0:0' if enabled else 'absent:3'
                    self.events.append(dict(case=key, action='frame_session', step=step, state=state))
                self.events.append(dict(case=key, action='lifecycle', active=enabled, page_ready=enabled,
                                        health='OK' if enabled else 'PENDING', counts=[[int(enabled)] * 2] * len(DOCS),
                                        delta=dict(inherited=count, pageSeeded=count, pageSkipped=0)))
                self.events.append(dict(case=key, action='released', state='released:3' if enabled else 'absent:3'))
                if enabled:
                    for legacy in ('native_bridge', 'cleanup'):
                        self.events.append(dict(case=key, action='execution', legacy=legacy, count=1, ok=True))
            workers = key in ('adblock.external.workers', 'adblock.external.disabled')
            if workers or key in ('adblock.frames.filter', 'adblock.frames.degraded'):
                mode = 'degraded' if key.endswith('.degraded') else 'normal'
                retained = int(key == 'adblock.external.disabled')
                for role in ROLES:
                    early = mode == 'normal' or role != ('nested' if package == STABLE else 'cross')
                    worker = workers or role == 'top'
                    self.events.append(dict(case=key, action='filter_frame', role=role, early=early and not retained,
                                            loads=1, reports=1, ad_get=retained, ad_executions=retained, control_get=1,
                                            allow_get=1, rewrite_get=1, rewrite_ok=True, track=retained,
                                            worker_get=int(worker), worker_track=retained, worker_ok=worker))
                self.events.append(dict(case=key, action='filter_targets', filtering=not retained, scripts=False,
                                        mode=mode, oopif=2, extra='https://private.invalid'))
            self.events.append(dict(case=key, action='end', status='pass'))
        self.save(folder)

    def save(self, folder):
        save(folder / 'plan.json', self.plan)
        save(folder / 'summary.json', self.summary)
        save(folder / 'cleanup.json', self.cleanup)
        (folder / 'events.jsonl').write_text(''.join(json.dumps(e) + '\n' for e in self.events))

    def check(self, success=False):
        output = StringIO()
        with redirect_stdout(output), redirect_stderr(output), patch.object(audit, 'discover', return_value=self.catalog):
            code = audit.main([str(self.stable), str(self.beta)])
        self.assertEqual(0 if success else 1, code)
        for private in (TEST_MODEL, 'c' * 64, 'private', '://', str(self.beta)):
            self.assertNotIn(private, output.getvalue())
        return output.getvalue()

    def test_pair_and_wrong_order(self):
        with patch('device_adb.discover_adb') as adb:
            self.assertEqual(2, self.check(True).count(f'{len(self.keys)} passed, {len(self.keys) + 1} connections'))
            self.stable, self.beta = self.beta, self.stable
            self.check()
            adb.assert_not_called()

    def test_selection_and_summary(self):
        self.plan['cases'][0] = self.plan['cases'][1]
        save(self.beta / 'plan.json', self.plan)
        self.check()
        self.plan['cases'].pop(0)
        del self.summary[self.keys[0]]
        self.save(self.beta)
        self.check()

    def test_observed_counts_and_degraded_results_per_browser(self):
        stable, beta = self.check(True).splitlines()
        self.assertIn('inherited=5 pageSeeded=5 pageSkipped=0', stable)
        self.assertIn('inherited=9 pageSeeded=9 pageSkipped=0', beta)
        self.assertIn('off=absent inherited=0 pageSeeded=0 pageSkipped=0', beta)
        self.assertIn('degraded early cross=True nested=False', stable)
        self.assertIn('degraded early cross=False nested=True', beta)
        row = next(e for e in self.events if e['action'] == 'lifecycle' and e['active'])
        row['page_ready'] = False
        row['delta']['pageSeeded'] = 0
        self.save(self.beta)
        self.assertIn('Page unavailable', self.check(True))

    def test_adblock_evidence(self):
        for case, action, changes in [
                ('lifecycle.frames', 'lifecycle', dict(active=False, health='private', counts=[], page_ready=1)),
                ('lifecycle.frames', 'released', dict(state='released:4')),
                ('lifecycle.frames', 'frame_session', dict(state='live:3:1:999:0:0:0')),
                ('lifecycle.disabled', 'frame_session', dict(state='absent:2')),
                ('lifecycle.disabled', 'released', dict(state='released:3')),
                ('lifecycle.frames', 'execution', dict(ok=False)),
                ('frames.degraded', 'filter_targets', dict(mode='normal', filtering=False, scripts=True, oopif=0)),
                ('frames.degraded', 'filter_frame', dict(early=False, role='private', ad_get=1, worker_ok=False)),
                ('frames.filter', 'filter_targets', dict(mode='degraded'))]:
            row = next(e for e in self.events if e['case'] == 'adblock.' + case and e['action'] == action
                       and (action != 'execution' or e['legacy'] == 'cleanup'))
            for field, value in changes.items():
                with self.subTest(case=case, field=field), patch.dict(row, {field: value}):
                    self.save(self.beta)
                    self.check()
            index = self.events.index(row)
            for copies in (0, 2):
                changed = self.events[:index] + [row] * copies + self.events[index + 1:]
                with self.subTest(case=case, action=action, copies=copies), patch.object(self, 'events', changed):
                    self.save(self.beta)
                    self.check()

    def test_nested_worker_replies_and_tracking(self):
        for key, wrong in [('adblock.external.workers', 1), ('adblock.external.disabled', 0)]:
            row = next(e for e in self.events if e['case'] == key and e.get('role') == 'nested')
            for field, value in [('worker_get', 2), ('worker_track', wrong), ('worker_ok', False)]:
                with self.subTest(case=key, field=field), patch.dict(row, {field: value}):
                    self.save(self.beta)
                    self.check()

    def test_native_and_page_deltas(self):
        for row in self.events:
            if row['action'] != 'lifecycle':
                continue
            changes = dict(pageSeeded=1, pageSkipped=True)
            if row['active']:
                changes.update(inherited=3, pageSkipped=1, pageSeeded=3)
            for field, value in changes.items():
                with self.subTest(case=row['case'], field=field), patch.dict(row['delta'], {field: value}):
                    self.save(self.beta)
                    self.check()

    def test_duplicate_summary_key_and_malformed_input(self):
        path = self.beta / 'summary.json'
        path.write_text('{"' + self.keys[0] + '":{"status":"fail"},' + path.read_text()[1:])
        self.check()
        path.unlink()
        self.check()
        path.write_text('https://private.invalid')
        self.check()

    def test_status_and_cleanup(self):
        for status in ('blocked', 'uncovered', 'cancelled', 'fail'):
            self.summary[self.keys[0]]['status'] = status
            save(self.beta / 'summary.json', self.summary)
            self.check()
        self.summary[self.keys[0]]['status'] = 'pass'
        first = self.cleanup[0]
        for replacement in ([dict(first, status='fail')], [first, first], []):
            save(self.beta / 'summary.json', self.summary)
            save(self.beta / 'cleanup.json', replacement + self.cleanup[1:])
            self.check()

    def test_event_identity_and_lifecycle(self):
        for action, changes in [
                ('device', dict(model='private', abi='other', chrome_package=STABLE, chrome_version='1.2.3.4',
                                chrome=['d' * 64], module='d' * 64)),
                ('devtools', dict(package=STABLE, version='1.2.3.4', socket='private')),
                ('start', dict(attempt=2)), ('end', dict(status='fail', case='https://private.invalid')),
                ('compatibility', dict(restarted=False))]:
            row = next(e for e in self.events if e['action'] == action)
            for field, value in changes.items():
                with self.subTest(action=action, field=field):
                    with patch.dict(row, {field: value}):
                        self.save(self.beta)
                        self.check()
            self.events.insert(self.events.index(row), row)
            self.save(self.beta)
            self.check()
            self.events.remove(row)

    def test_module_must_match_across_runs_and_be_a_digest(self):
        for module in ('d' * 64, ''):
            for e in self.events:
                if e['action'] == 'device':
                    e['module'] = module
            self.save(self.beta)
            self.check()

    def test_restart_connection_cannot_be_missing_or_borrowed(self):
        reconnect = next(e for e in self.events if e.get('socket') == 'pid')
        self.events.remove(reconnect)
        self.save(self.beta)
        self.check()
        self.events.insert(3, dict(reconnect, case=self.keys[0]))
        self.save(self.beta)
        self.check()
