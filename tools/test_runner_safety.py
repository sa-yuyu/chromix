import hashlib
import json
import os
from pathlib import Path
import runpy
import unittest
from unittest.mock import patch

import device_adb

runner = runpy.run_path(str(Path(__file__).with_name('test')))


class RunnerSafety(unittest.TestCase):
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
