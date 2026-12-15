import unittest
from unittest.mock import patch

import chrome_ui


TREE = ('ACTIVITY com.android.chrome/example\n'
        '  Parent{aa V.ED 100,60-500,420}\n'
        '    Button{bb VFED 10,0-30,20 app:id/plus}\n'
        '  Parent{cc I.ED 0,0-200,100}\n'
        '    Button{dd VFED 0,0-20,20 app:id/plus}\n')


class ChromeUiTest(unittest.TestCase):
    def test_hidden_ancestors_and_other_packages(self):
        self.assertEqual([(110, 60, 130, 80)], list(chrome_ui.buttons(TREE, 'plus')))
        self.assertEqual([], list(chrome_ui.buttons(TREE.replace('com.android.chrome', 'other'), 'plus')))

    @patch('chrome_ui.time.sleep')
    @patch('chrome_ui.shell')
    def test_overlay_and_focus_change_reset_stability(self, shell, _sleep):
        clear = 'headsUpPinned=false'
        focus = 'mCurrentFocus=Window{abc u0 com.android.chrome/Main}'
        shell.side_effect = [clear, TREE, focus, 'headsUpPinned=true', clear, TREE, '',
                             clear, TREE + TREE, focus, clear, TREE, focus, clear, TREE, focus,
                             'Task{#3 A=10:com.android.chrome type=standard mode=fullscreen}', clear, '']
        chrome_ui.tap('plus')
        taps = [c.args[0] for c in shell.call_args_list if c.args[0].startswith('input')]
        self.assertEqual(['input tap 120 70'], taps)

    @patch('chrome_ui.shell')
    def test_reject_split_or_unknown_mode(self, shell):
        for tasks in ('', 'Task{#3 A=10:com.android.chrome type=standard mode=multi-window}'):
            shell.return_value = tasks
            self.assertFalse(chrome_ui.fullscreen())
