from collections import Counter
import unittest

from regression.popup import validate
from regression.runner import Failure


class PopupEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.gets = Counter(['parent', 'first', 'second'])
        self.rows = {'parent': [{'ready': True}]}
        for index, key in enumerate(('first', 'second')):
            self.rows[key] = [dict(key=key, openerPresent=True, sameOrigin=True, accessDenied=False, origin=1000 + index,
                                   visible=True, dcl=30, load=40, done=3240, events=[
                dict(key=key, body=True, page=True, realm='page', unprivileged=True, state='complete', phase=phase, ms=60+i)
                for i, phase in enumerate(('end', 'idle'))])]
        self.events = self.rows['first'][0]['events']

    def test_page_access_is_required_on_both_navigations(self):
        validate(self.rows, self.gets, True)
        for key in ('first', 'second'):
            event = self.rows[key][0]['events'][0]
            event['page'] = False
            with self.assertRaisesRegex(Failure, key + '/end: page context unavailable'):
                validate(self.rows, self.gets, True)
            event['page'] = True

    def test_independent_failures_are_reported_together(self):
        self.events[0].update(ms=20, unprivileged=False)
        self.rows['second'][0]['events'][1]['realm'] = 'content'
        with self.assertRaises(Failure) as exc:
            validate(self.rows, self.gets, True, gm=True)
        for reason in ('execution time', 'unexpected privileges', 'page context', 'GM round trip'):
            self.assertIn(reason, str(exc.exception))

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

    def test_cross_origin_requires_blocked_access_and_isolated_gm(self):
        for key in ('first', 'second'):
            doc = self.rows[key][0]
            doc.update(sameOrigin=False, accessDenied=True,
                       gm=[dict(key=key, storage=True, batch=True, xhr=True,
                                realm='content', page=False, pageBuiltin=False)])
            for event in doc['events']:
                event.update(page=False, realm='content')
        validate(self.rows, self.gets, True, gm=True, cross=True)
        self.rows['first'][0]['accessDenied'] = False
        with self.assertRaisesRegex(Failure, 'wrong document or opener'):
            validate(self.rows, self.gets, True, gm=True, cross=True)
        self.rows['first'][0]['accessDenied'] = True
        self.rows['second'][0]['gm'][0]['pageBuiltin'] = True
        with self.assertRaisesRegex(Failure, 'unexpected GM execution environment'):
            validate(self.rows, self.gets, True, gm=True, cross=True)

    def test_detachment_requires_proof_and_both_documents_stay_isolated(self):
        for key in ('first', 'second'):
            doc = self.rows[key][0]
            doc.update(sameOrigin=False, openerPresent=False, detached=(key == 'first'),
                       gm=[dict(key=key, storage=True, batch=True, xhr=True,
                                realm='content', page=False, pageBuiltin=False)])
            for event in doc['events']:
                event.update(page=False, realm='content')
        validate(self.rows, self.gets, True, gm=True, sever=True)
        self.rows['second'][0]['gm'][0].update(realm='page', page=True)
        with self.assertRaisesRegex(Failure, 'second: unexpected GM execution environment'):
            validate(self.rows, self.gets, True, gm=True, sever=True)
        self.rows['first'][0]['detached'] = False
        with self.assertRaisesRegex(Failure, 'first: wrong document or opener'):
            validate(self.rows, self.gets, True, gm=True, sever=True)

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
            self.rows[key][0]['gm'] = [dict(key=key, storage=True, batch=True, xhr=True,
                                              realm='content', page=False, pageBuiltin=False)]
        validate(self.rows, self.gets, True, gm=True)
        self.rows['second'][0]['gm'][0]['batch'] = False
        with self.assertRaisesRegex(Failure, 'GM round trip'):
            validate(self.rows, self.gets, True, gm=True)
