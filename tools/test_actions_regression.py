import unittest
from collections import Counter

from regression.actions import ROLES, validate
from regression.runner import Failure


class ActionEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.gets = Counter(ROLES)
        self.rows = {role: [dict(doc=role, phase='ready', calls=0, ok=True),
                            dict(doc=role, phase='called', calls=1, ok=True)] for role in ROLES}

    def check(self, expected=ROLES, logs='1:1:1:0'):
        validate(self.gets, self.rows, expected, logs)

    def test_wrong_frame_at_dispatch(self):
        self.rows['same'].pop()
        self.rows['nested'].pop()
        with self.assertRaises(Failure):
            self.check(('main', 'same'))

    def test_reload_or_stale_callback(self):
        self.check()
        self.gets['nested'] += 1
        with self.assertRaises(Failure):
            self.check()
        self.gets['nested'] -= 1
        self.rows['nested'][1]['doc'] = 'previous'
        with self.assertRaises(Failure):
            self.check()

    def test_duplicate_callback(self):
        self.rows['cross'].append(self.rows['cross'][1])
        with self.assertRaises(Failure):
            self.check()

    def test_logs_require_native_counts_and_js_result(self):
        for logs in ('0:1:1:0', '1:2:1:0', '1:1:0:1', '1:1:1:1'):
            with self.subTest(logs=logs), self.assertRaises(Failure):
                self.check(logs=logs)
        self.rows['main'][0]['ok'] = False
        with self.assertRaises(Failure):
            self.check()
