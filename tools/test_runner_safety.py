import hashlib
import json
import os
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import Mock, patch

import device_adb
import debug_settings

runner = runpy.run_path(str(Path(__file__).with_name('test')))


class RunnerSafety(unittest.TestCase):
    def test_android_suite_discovers_all_test_packages_in_one_process(self):
        step, = runner['run_android_instrument']('adb', None, no_install=True, use_daemon=False,
                                                dry_run=True, verbose=False)
        self.assertEqual('[dry-run] adb shell am instrument -w -e package io.github.chromix '
                         + runner['TEST_PKG'] + '/android.test.InstrumentationTestRunner', step.output)
        for source in runner['ANDROID_TEST_DIR'].rglob('*.java'):
            with self.subTest(source=source):
                self.assertRegex(source.read_text(encoding='utf-8'),
                                 r'(?m)^package\s+io\.github\.chromix(?:\.\w+)*\s*;')

    def test_android_suite_preserves_explicit_filters(self):
        resolve = runner['resolve_android_test_filter']
        self.assertEqual(['-e', 'package', 'io.github.chromix'], resolve('io.github.chromix'))
        self.assertEqual(['-e', 'package', 'io.github.chromix.ui'], resolve('ui'))
        name = 'io.github.chromix.ui.QrScanToolsDeviceTest'
        self.assertEqual(['-e', 'class', name], resolve('QrScanToolsDeviceTest'))
        method = name + '#testEqualCirclesAndStableTorchLabel'
        self.assertEqual(['-e', 'class', method], resolve(method))

    def test_cleanup_keeps_original_failure_and_all_restore_errors(self):
        for name in ('func:hooks+webrtc', 'func:off-state'):
            for ok in (True, False):
                for errors in ([], ['restore A', 'restore B']):
                    with self.subTest(name=name, ok=ok, errors=errors):
                        detail = 'passed' if ok else 'original failure'
                        step = runner['StepResult'](name, ok, 0, detail, 'evidence')
                        result = runner['cleanup_result'](step, errors, 0)
                        self.assertEqual(result.ok, ok and not errors)
                        self.assertTrue(result.detail.startswith(detail))
                        self.assertTrue(result.output.startswith('evidence'))
                        for error in errors:
                            self.assertIn(error, result.detail)
                            self.assertIn(error, result.output)

    def test_fixture_cleanup_runs_all_actions_without_replacing_body_error(self):
        errors = []
        cleanup = Mock(side_effect=[RuntimeError("first"), RuntimeError("second")])
        with self.assertRaisesRegex(AssertionError, "original"), runner["ExitStack"]() as stack:
            for _ in range(2):
                stack.callback(runner["collect_cleanup"], errors, cleanup)
            raise AssertionError("original")
        self.assertEqual(["cleanup: first", "cleanup: second"], errors)

    def test_tab_pressure_flags_are_scoped_and_removed_on_failure(self):
        isolated = runner['isolated_chrome']
        for stress in (True, False):
            commands = []

            def adb(*args):
                commands.append(' '.join(args))
                return 'null' if 'settings get global' in commands[-1] else ''

            with self.subTest(stress=stress), patch.dict(isolated.__wrapped__.__globals__, adb_cmd=adb):
                with self.assertRaises(KeyboardInterrupt):
                    with isolated('mock-device-adb', tab_stress=True) if stress else isolated('mock-device-adb'):
                        raise KeyboardInterrupt
                write, = [cmd for cmd in commands if 'echo chrome' in cmd]
                self.assertIn('--site-per-process', write)
                self.assertEqual('--renderer-process-limit=48' in write, stress)
                self.assertTrue(any('rm -f ' + runner['CHROME_FLAGS'] in cmd for cmd in commands))
                self.assertTrue(any('am clear-debug-app' in cmd for cmd in commands))

    def test_downgrade_is_only_requested_for_restore(self):
        install = runner['ensure_device_apk']
        apk = Path(__file__)
        for restoring, flags in ((False, []), (True, ['-d'])):
            with self.subTest(restoring=restoring):
                adb = Mock(side_effect=['package:/base.apk', '0' * 64, 'Success'])
                with patch.dict(install.__globals__, adb_cmd=adb):
                    install('adb', apk, 'fixture', dry_run=False, restoring=restoring)
                adb.assert_called_with('adb', 'install', '-r', *flags, str(apk), timeout=120)

    def test_interrupted_test_restores_apk_or_preserves_verified_backup(self):
        original = runner['original_apk']
        payload = b'original apk'
        old = ('/base.apk', hashlib.sha256(payload).hexdigest())
        changed = ('/base.apk', '0' * 64)

        def pull(adb, operation, source, target):
            self.assertEqual((operation, source), ('pull', old[0]))
            Path(target).write_bytes(payload)

        for restored in (True, False):
            with self.subTest(restored=restored), tempfile.TemporaryDirectory() as folder:
                digest = Mock(side_effect=[old, changed, old if restored else changed])
                install = Mock()
                log = Mock()
                with patch.object(tempfile, 'mkdtemp', return_value=folder), \
                        patch.dict(original.__wrapped__.__globals__, adb_cmd=pull, installed_digest=digest,
                                   ensure_device_apk=install, log=log):
                    expected = (KeyboardInterrupt, 'cancelled') if restored else (RuntimeError, 'Restore digest mismatch')
                    with self.assertRaisesRegex(*expected), original('adb', 'fixture'):
                        raise KeyboardInterrupt('cancelled')
                backup = Path(folder) / 'base.apk'
                install.assert_called_once_with('adb', backup, 'fixture', dry_run=False, restoring=True)
                if restored:
                    self.assertFalse(backup.exists())
                    log.assert_not_called()
                else:
                    self.assertEqual(payload, backup.read_bytes())
                    self.assertIn(str(backup), log.call_args.args[0])

    def test_restore_reports_all_failures_and_continues(self):
        changed = []

        def broadcast(op, value=None, key=None):
            if op == 'set':
                changed.append(key)
                if key == 'userscripts.enabled':
                    raise RuntimeError('broadcast failed')
            return {'enabled': False}

        baseline = {'chrome.hideSearchHistory': False, 'userscripts.enabled': False,
                    'chrome.confirmDownload': True, 'adblock.enabled': False}
        with patch.object(debug_settings, 'broadcast', side_effect=broadcast), \
                patch.object(debug_settings, 'wait_applied') as wait:
            errors = runner['restore_settings'](baseline)
        self.assertEqual(list(baseline), changed)
        wait.assert_called_once()
        self.assertEqual(['userscripts.enabled: broadcast failed',
                          'chrome.confirmDownload: restored value mismatch'], errors)

    def test_failed_receiver_is_retried_for_next_setting(self):
        restore = runner['restore_settings']
        with patch.dict(restore.__globals__, ensure_chrome_debug_receiver=unittest.mock.Mock(
                side_effect=[RuntimeError('receiver unavailable'), {}])), \
                patch.object(debug_settings, 'broadcast', return_value={'enabled': True}) as broadcast:
            errors = restore({'adblock.enabled': False, 'userscripts.enabled': True}, reconnect_adb='fixture')
        self.assertEqual(['adblock.enabled: receiver unavailable'], errors)
        broadcast.assert_called_with('get', key='userscripts.enabled')

    def test_standalone_and_nested_operations_recheck_before_binding(self):
        identity = {'ANDROID_SERIAL': 'other', 'CHROMIX_DEVICE_MODEL': 'other',
                    'CHROMIX_DEVICE_SHA256': 'stale', 'ADB': '/fake/adb'}
        with patch.dict(os.environ, identity, clear=True), patch('shutil.which', side_effect=lambda p: p), \
                patch('subprocess.check_output') as devices:
            devices.return_value = 'other device model:other\nfixture device model:25060RK16C\n'
            expected = ['/fake/adb', '-s', 'fixture', 'shell', 'id']
            self.assertEqual(expected, device_adb.command(['shell', 'id']))
            self.assertEqual(device_adb.WRAPPER, runner['discover_adb']())
            self.assertEqual('fixture', os.environ['ANDROID_SERIAL'])
            self.assertEqual(expected, device_adb.command(['shell', 'id']))
            devices.return_value = 'replacement device model:25060RK16C\n'
            with self.assertRaises(RuntimeError):
                device_adb.command(['install', 'test.apk'])
            self.assertEqual(4, devices.call_count)
            devices.assert_called_with(['/fake/adb', 'devices', '-l'], text=True, timeout=10)
        with patch.dict(os.environ, {}, clear=True), patch('subprocess.check_output', return_value=devices.return_value):
            self.assertEqual('replacement', device_adb.verify('adb'))

    def test_deny_selector_overrides_and_global_commands(self):
        with patch('subprocess.check_output') as devices:
            for args in ([], ['-s', 'other', 'shell'], ['kill-server'], ['forward', '--remove-all']):
                with self.assertRaises(ValueError):
                    device_adb.command(args)
            devices.assert_not_called()

    def test_requires_unique_approved_online_phone(self):
        approved = 'fixture device product:lab model:25060RK16C transport_id:2\n'
        with patch.dict(os.environ, {}, clear=True), patch('subprocess.check_output') as devices:
            for listing in ('', approved * 2, 'fixture offline model:25060RK16C',
                            'fixture unauthorized model:25060RK16C', 'other device model:25060RK16CX',
                            'other device product:25060RK16C', approved + 'other device model:25060RK16C',
                            approved + 'other offline model:25060RK16C', approved + 'fixture device model:other'):
                devices.return_value = listing
                with self.subTest(listing=listing), self.assertRaises(RuntimeError):
                    device_adb.verify('adb')
            devices.return_value = 'List of devices attached\nother device model:other\n' + approved
            self.assertEqual('fixture', device_adb.verify('adb'))

    def test_wireless_service_name_with_spaces_is_one_selector(self):
        name = 'lab (2)._adb-tls-connect._tcp'
        listing = f'{name} device product:test model:25060RK16C device:lab transport_id:5\n'
        with patch.dict(os.environ, {}, clear=True), patch.object(device_adb, 'real_adb', return_value='adb'), \
                patch('subprocess.check_output', return_value=listing):
            self.assertEqual(['adb', '-s', name, 'get-state'], device_adb.command(['get-state']))

    def test_redacted_json_remains_parseable(self):
        source = json.dumps({'token': 'sample"quoted', 'cookie': 'sample'})
        output = runner['redact'](source)
        self.assertNotIn('sample', output)
        self.assertEqual('[redacted]', json.loads(output)['token'])
