from collections import Counter
import unittest

from regression.popup import validate
from regression.runner import Failure


class PopupEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.gets = Counter(['parent', 'first', 'second'])
        self.rows = {'parent': [{'ready': True}]}
        for index, key in enumerate(('first', 'second')):
            self.rows[key] = [dict(key=key, openerPresent=True, sameOrigin=True, origin=1000 + index,
                                   visible=True, dcl=30, load=40, done=3240, events=[
                dict(key=key, body=True, page=bool(index), state='complete', phase=phase, ms=60+i)
                for i, phase in enumerate(('end', 'idle'))])]
        self.events = self.rows['first'][0]['events']

    def test_recovered_and_normal_are_distinct(self):
        validate(self.rows, self.gets, True)
        self.events[0]['page'] = True
        with self.assertRaises(Failure):
            validate(self.rows, self.gets, True)

    def test_no_injection_before_fix(self):
        self.events.clear()
        with self.assertRaisesRegex(Failure, 'missing or duplicate script'):
            validate(self.rows, self.gets, True)

    def test_duplicate_even_when_both_phases_arrived(self):
        self.events.append(self.events[0])
        with self.assertRaises(Failure):
            validate(self.rows, self.gets, True)

    def test_wrong_document(self):
        self.events[0]['key'] = 'second'
        with self.assertRaises(Failure):
            validate(self.rows, self.gets, True)

    def test_extra_navigation(self):
        self.gets['first'] += 1
        with self.assertRaises(Failure):
            validate(self.rows, self.gets, True)

    def test_short_sample(self):
        self.rows['second'][0]['done'] = 1500
        with self.assertRaises(Failure):
            validate(self.rows, self.gets, True)

    def test_gm_continuity_needs_both_matching_replies(self):
        for key in ('first', 'second'):
            self.rows[key][0]['gm'] = [dict(key=key, storage=True, tab=True, xhr=True)]
        validate(self.rows, self.gets, True, gm=True)
        self.rows['second'][0]['gm'][0]['tab'] = False
        with self.assertRaisesRegex(Failure, 'GM round trip'):
            validate(self.rows, self.gets, True, gm=True)
