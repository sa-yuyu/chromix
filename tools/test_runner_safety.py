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
        identity = {'ANDROID_SERIAL': 'fixture', 'CHROMIX_DEVICE_MODEL': 'lab',
                    'CHROMIX_DEVICE_SHA256': hashlib.sha256(b'fixture').hexdigest(),
                    'ADB': '/fake/adb'}
        with patch.dict(os.environ, identity), patch('shutil.which', side_effect=lambda p: p), \
                patch('subprocess.check_output') as devices:
            devices.return_value = 'other device model:lab\nfixture device model:lab\n'
            expected = ['/fake/adb', '-s', 'fixture', 'shell', 'id']
            self.assertEqual(expected, device_adb.command(['shell', 'id']))
            self.assertEqual(device_adb.WRAPPER, runner['discover_adb']())
            self.assertEqual(expected, device_adb.command(['shell', 'id']))
            devices.return_value = 'other device model:lab\n'
            with self.assertRaises(RuntimeError):
                device_adb.command(['install', 'test.apk'])
            self.assertEqual(4, devices.call_count)
            devices.assert_called_with(['/fake/adb', 'devices', '-l'], text=True, timeout=10)

    def test_deny_selector_overrides_global_commands_and_missing_approval(self):
        with patch.dict(os.environ, {}, clear=True), patch.object(device_adb, 'real_adb', return_value='fake'), \
                patch('subprocess.check_output') as devices:
            for args in ([], ['-s', 'other', 'shell'], ['kill-server'], ['forward', '--remove-all']):
                with self.assertRaises(ValueError):
                    device_adb.command(args)
            with self.assertRaises(RuntimeError):
                device_adb.command(['shell', 'id'])
            devices.assert_not_called()

    def test_requires_unique_approved_online_phone(self):
        approved = 'fixture device model:lab\n'
        with patch.dict(os.environ, {'ANDROID_SERIAL': 'fixture', 'CHROMIX_DEVICE_MODEL': 'lab',
                                     'CHROMIX_DEVICE_SHA256': hashlib.sha256(b'fixture').hexdigest()}), \
                patch('subprocess.check_output') as devices:
            for listing in ('', approved * 2, 'fixture offline model:lab', 'fixture device model:other'):
                devices.return_value = listing
                with self.assertRaises(RuntimeError):
                    device_adb.verify('adb')
            devices.return_value = 'other device model:other\n' + approved
            self.assertEqual('fixture', device_adb.verify('adb'))
            os.environ['ANDROID_SERIAL'] = 'other'
            with self.assertRaises(RuntimeError):
                device_adb.verify('adb')

    def test_incomplete_result_is_not_a_pass(self):
        complete = runner['selftest_complete']
        sample = dict(passed=1, results=[dict(status='passed')])
        self.assertTrue(complete(sample))
        for key in ('pending', 'cancelled', 'failed', 'running'):
            self.assertFalse(complete({**sample, key: 1}))
            self.assertFalse(complete(dict(passed=1, results=sample['results'] + [dict(status=key)])))

    def test_redacted_json_remains_parseable(self):
        source = json.dumps({'token': 'sample"quoted', 'cookie': 'sample'})
        output = runner['redact'](source)
        self.assertNotIn('sample', output)
        self.assertEqual('[redacted]', json.loads(output)['token'])
