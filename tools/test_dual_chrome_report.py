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
            self.assertEqual(2, self.check(True).count('17 passed, 18 connections'))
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
