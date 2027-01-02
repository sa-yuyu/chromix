"""Offline tests for choosing the Android browser in a local regression."""
import contextlib
from io import StringIO
import json
import runpy
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import debug_settings
from regression import runner
from regression.pages import prepare_browser
from regression.plan import ROOT, discover, select
import test_cold_start as cold


BETA = 'com.chrome.beta'
CASES = {'adblock.external.workers', 'adblock.external.disabled',
         'adblock.frames.both', 'adblock.frames.filter', 'adblock.frames.degraded', 'adblock.lifecycle.frames',
         'adblock.frames.scripts', 'adblock.frames.neither', 'scripts.compat.sync',
         'scripts.compat.values_start', 'scripts.compat.values_page', 'scripts.compat.values_end',
         'adblock.lifecycle.disabled', 'scripts.compat.values_independent', 'scripts.compat.restart',
         'scripts.compat.cross_history', 'scripts.compat.fallback',
         'scripts.documents.late_frames', 'scripts.documents.churn'}


class ChromeTargetTest(unittest.TestCase):
    def test_single_case_previews_keep_the_original_stable_selection(self):
        def preview(case, *args):
            with contextlib.redirect_stdout(StringIO()) as output:
                self.assertEqual(0, runner.main(['case', case, *args, '--dry-run']))
            return output.getvalue().splitlines()

        with patch('device_adb.discover_adb') as device, patch.object(runner, 'discover', return_value=discover()):
            for case in sorted(CASES):
                with self.subTest(case=case):
                    original = preview(case)
                    self.assertEqual([case], [line.split()[0] for line in original])
                    self.assertEqual(original, preview(case, '--chrome-package', cold.CHROME))
                    self.assertEqual(['Chrome package ' + BETA, *original], preview(case, '--chrome-package', BETA))
            device.assert_not_called()

    def test_selection_is_explicit_and_bounded(self):
        selected = select(discover(), 'check', tag='dual_chrome')
        self.assertEqual(CASES, {case.id for case, _ in selected})
        with patch('device_adb.discover_adb') as discover_device, contextlib.redirect_stdout(StringIO()):
            for package in (BETA, cold.CHROME):
                self.assertEqual(0, runner.main(['check', '--tag', 'dual_chrome',
                                                 '--chrome-package', package, '--dry-run']))
            for args in (['case', 'scripts.compat.restart', '--chrome-package', 'other'],
                         ['case', 'tabs.pages.isolated', '--chrome-package', BETA],
                         ['check', '--tag', 'external_scripts', '--chrome-package', BETA],
                         ['suite', 'scripts', '--chrome-package', BETA]):
                with contextlib.redirect_stderr(StringIO()), self.assertRaises(SystemExit):
                    runner.main([*args, '--dry-run'])
            discover_device.assert_not_called()
        self.assertEqual(cold.CHROME, runner.Context(None, None).chrome_package)

    def test_preflight_uses_active_package_and_rejects_ambiguous_versions(self):
        ctx = runner.Context(None, SimpleNamespace(chrome_package=BETA))
        ctx.case = SimpleNamespace(tags=['dual_chrome'], requires=['device'])
        ctx.event = Mock()

        def command(*args):
            if args[1] == 'pm':
                return 'package:/base.apk'
            if args[1:3] == ('dumpsys', 'package'):
                self.assertEqual(BETA, args[3])
                return versions
            return 'fixture'

        with patch('device_adb.discover_adb', return_value='wrapper'), patch.object(cold, 'adb', side_effect=command):
            versions = '  versionName=1.2.3.4\nHidden system packages:\n  versionName=0.1.2.3'
            ctx.preflight()
            self.assertEqual('1.2.3.4', ctx.event.call_args.kwargs['chrome_version'])
            self.assertEqual(BETA, ctx.event.call_args.kwargs['chrome_package'])
            versions = '  versionName=1.2.3.4\n  versionName=0.1.2.3'
            with self.assertRaises(runner.Blocked):
                ctx.preflight()

    def test_dual_cases_cannot_fall_back_to_unverified_forward(self):
        for package in (cold.CHROME, BETA):
            ctx = SimpleNamespace(chrome_package=package, chrome_version=None,
                                  case=SimpleNamespace(tags=['dual_chrome']))
            with self.subTest(package=package), patch.object(cold, 'adb') as adb, \
                    patch.object(cold, 'install_fixture') as fixture:
                with self.assertRaises(runner.Blocked):
                    prepare_browser(ctx, [])
                adb.assert_not_called()
                fixture.assert_not_called()

    def test_settings_and_fixture_are_scoped_including_removal(self):
        with patch.object(cold, 'ensure_test_apk', return_value='/fixture.apk'), \
                patch.object(cold, 'adb', return_value='123') as adb:
            helper = cold.install_fixture(BETA)
            helper('install', 'key', 'source')
            helper('remove', 'key')
            cold.stop(BETA)
            for call in adb.call_args_list:
                self.assertIn(BETA, ' '.join(call.args))
                self.assertNotIn(cold.CHROME, ' '.join(call.args))
        reply = dict(instance='test', enabled=False, generation=1, targetGeneration=1,
                     preparing=False, ready=False, error=None)
        with patch('subprocess.check_output', return_value='Broadcast completed: result=-1, data="' +
                   json.dumps(reply) + '"') as command:
            receipt = debug_settings.broadcast('filter_fixture', package=BETA)
            debug_settings.wait_applied(receipt, 1, package=BETA)
            debug_settings.broadcast('get')
            self.assertEqual([BETA, BETA, cold.CHROME],
                             [c.args[0][c.args[0].index('-p')+1] for c in command.call_args_list])

    def test_observer_only_borrows_verified_forward(self):
        watch = runpy.run_path(str(ROOT/'tools/test'))['watch_frames']
        with patch('subprocess.Popen') as node, patch('subprocess.check_output') as adb:
            with watch('wrapper', port='4321'):
                pass
            self.assertEqual('4321', node.call_args.args[0][-1])
            adb.assert_not_called()


class DevToolsTest(unittest.TestCase):
    def setUp(self):
        from regression.chrome import DevTools
        self.adb = Mock(side_effect=self.command)
        self.pid, self.inode = '123', '81'
        self.suffix = ''
        self.version = '1.2.3.4'
        self.devtools = DevTools(self.adb, BETA, self.version, Mock())
        query = patch('regression.chrome.request', return_value=json.dumps(
            {'Browser': 'Chrome/'+self.version, 'Android-Package': BETA}).encode())
        self.request = query.start()
        self.addCleanup(query.stop)
        delay = patch('regression.chrome.time.sleep')
        delay.start()
        self.addCleanup(delay.stop)

    def command(self, *args):
        if args[:3] == ('shell', 'su', '-c'):
            return (self.pid + '\n0000: 00000002 00000000 00010000 0001 01 81 @chrome_devtools_remote'
                    + self.suffix + '\nsocket:[' + self.inode + ']')
        if args[:2] == ('forward', 'tcp:0'):
            return '4321'
        if args != ('forward', '--remove', 'tcp:4321'):
            self.fail('unexpected command')

    def test_owned_default_and_pid_socket_after_restart(self):
        self.devtools.connect(self.pid)
        self.adb.assert_any_call('forward', 'tcp:0', 'localabstract:chrome_devtools_remote')
        self.pid, self.suffix = '456', '_456'
        with self.assertRaises(runner.Blocked):
            self.devtools('close/owned')
        self.devtools.connect(self.pid)
        self.adb.assert_any_call('forward', 'tcp:0', 'localabstract:chrome_devtools_remote_456')
        self.devtools.close()
        self.assertEqual(2, sum(c.args[1] == '--remove' for c in self.adb.call_args_list))

    def test_wrong_socket_owner_or_ambiguous_pid_never_forwarded(self):
        for self.pid, self.inode in [('123', '82'), ('123 456', '81'), ('456', '81')]:
            with self.assertRaises(runner.Blocked):
                self.devtools.connect('123')
        self.assertFalse(any(c.args[0] == 'forward' for c in self.adb.call_args_list))
        self.request.assert_not_called()

    def test_changed_owner_blocks_both_frame_observer_and_tab_cleanup(self):
        self.devtools.connect(self.pid)
        self.request.reset_mock()
        self.inode = '82'
        with self.assertRaises(runner.Blocked):
            _ = self.devtools.port
        with self.assertRaises(runner.Blocked):
            self.devtools('close/owned')
        self.request.assert_not_called()
        self.devtools.close()
        self.adb.assert_called_with('forward', '--remove', 'tcp:4321')

    def test_wrong_version_or_package_drops_forward(self):
        for reply in [{'Browser': 'Chrome/0'}, {'Browser': 'Chrome/'+self.version, 'Android-Package': cold.CHROME}]:
            self.adb.reset_mock()
            self.request.return_value = json.dumps(reply).encode()
            with self.assertRaises(runner.Blocked):
                self.devtools.connect('123')
            self.adb.assert_any_call('forward', '--remove', 'tcp:4321')

    def test_interrupted_verification_releases_port(self):
        self.request.side_effect = KeyboardInterrupt
        with self.assertRaises(KeyboardInterrupt):
            self.devtools.connect('123')
        self.adb.assert_any_call('forward', '--remove', 'tcp:4321')
