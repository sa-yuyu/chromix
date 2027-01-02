"""Offline checks for the two warm navigation scopes."""
from unittest import TestCase
from unittest.mock import patch

import test_warm_navigation as warm


class WarmNavigationTest(TestCase):
    def test_each_scope_isolates_scripts_and_cleans_up_after_launch_failure(self):
        for noframes in (False, True):
            with self.subTest(noframes=noframes):
                calls = []

                def helper(op, key, source=None):
                    calls.append((op, key))
                    if source is not None:
                        self.assertEqual(noframes, '// @noframes\n' in source)
                        return '2'

                def adb(*args):
                    if args[0] == 'reverse':
                        return '1234'
                    raise RuntimeError('launch failed')

                with patch.object(warm, 'install_fixture', return_value=helper), \
                        patch.object(warm, 'stop', side_effect=lambda: calls.append('stop')), \
                        patch.object(warm, 'close_pages'), patch.object(warm, 'adb', side_effect=adb):
                    with self.assertRaisesRegex(RuntimeError, 'launch failed'):
                        warm.run_scope(1, noframes=noframes)
                key = calls[1][1]
                self.assertEqual(['stop', ('warm-install', key), 'stop', ('warm-remove', key)], calls)

    def test_wait_count_requires_exactly_one_extra_wait_only_for_subframes(self):
        matched = [('true', '10')] * 5
        extra = matched + [('true', '20')]
        self.assertFalse(warm.check_waits(1, True, matched, matched))
        self.assertTrue(warm.check_waits(1, True, matched, extra))
        self.assertFalse(warm.check_waits(1, False, matched, extra))
        self.assertTrue(warm.check_waits(1, False, matched, matched))
