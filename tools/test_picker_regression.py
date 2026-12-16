import unittest

from regression.picker import picker_window, picker_button, validate
from regression.runner import Failure


class PickerTest(unittest.TestCase):
    def test_ownership_and_offsets(self):
        dump = '''  ACTIVITY com.google.android.documentsui/com.android.documentsui.picker.PickActivity abcd
           FrameLayout{aa V.E...... ........ 25,50-800,1000}
             TextView{ab V.E...... ........ 1,1-80,50} owned.txt
             Button{bb VFED..C.. ........ 5,100-105,160 android:id/button1}'''
        window = picker_window(dump)
        self.assertEqual(picker_button(window, 'owned.txt'), (80,180))
        self.assertIsNone(picker_button(window, 'unrelated.txt'))
        self.assertIsNone(picker_button(window.replace('V.E.', 'G.E.'), 'owned.txt'))
        self.assertEqual(picker_window(dump+'\n  ACTIVITY other/App '), '')
        self.assertIsNone(picker_button(window+'\n'+window, 'owned.txt'))

    def test_wrong_or_duplicate_callbacks(self):
        rows = [{'stage':'ready'}, {'stage':'save','ok':True,'calls':['load','end']}]
        for calls in (['load','end'], ['abort','abort','end'], ['error','end'], ['abort']):
            with self.assertRaises(Failure):
                validate(rows + [{'stage':'cancel','ok':True,'calls':calls}])
