import unittest

from regression.runner import Failure
from regression.system_actions import validate


class SystemEvidenceTest(unittest.TestCase):
    def test_reload_requires_new_document_and_second_request(self):
        row = dict(name='reloaded', events=[], doc=102)
        validate('reloaded', row, 2, 101)
        for loads, previous in [(1,101), (2,102), (3,101)]:
            with self.assertRaises(Failure):
                validate('reloaded', row, loads, previous)

    def test_click_requires_exactly_one_callback_before_done(self):
        before = ['text','html','first','second','timeout']
        for calls in (['click'], ['clicked','clicked','click'], ['click','clicked']):
            with self.assertRaises(Failure):
                validate('clicked', dict(name='clicked', events=before+calls, doc=101), 1, 101)

    def test_clipboard_does_not_accept_stale_or_repeated_events(self):
        for calls in (['text'], ['text','html','html'], ['html','text']):
            with self.assertRaises(Failure):
                validate('html', dict(name='html', events=calls, doc=101), 1, 101)

    def test_unplanned_navigation_before_leave_is_not_cleanup(self):
        with self.assertRaises(Failure):
            validate('second',dict(name='second', events=['text','html','first'],doc=102),1,101)
