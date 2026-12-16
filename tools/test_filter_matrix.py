import unittest
from collections import Counter

from regression.filter_evidence import compare_filters
from regression.filter_matrix import CHILDREN, ROLES, query_result, validate
from regression.runner import Failure


class FilterMatrixTest(unittest.TestCase):
    def setUp(self):
        self.rows = {r: [dict(role=r, doc=r, initial=0, runs=0, early=True, excepted=False,
                              childDocs={c:c for c in CHILDREN.get(r, ())}, elements=[True,True,False],
                              control=['load',1], allow=['load',1], blocked=['error',0],
                              rewrite={'exact':True,'track':False})] for r in ROLES}
        self.hits = Counter((r,name) for r in ROLES for name in ('page','control','allow','rewrite'))
        self.rows['top'][0]['worker'] = {'exact':True,'track':False}
        self.hits['top','worker'] = self.hits['top','query-worker.js'] = 1
        validate(self.rows, self.hits, False, True)

    def test_worker_must_be_attributed_to_its_own_document(self):
        for role in ROLES[1:]:
            self.rows[role][0]['worker'] = {'exact':True,'track':False}
            self.hits[role,'worker'] = self.hits[role,'query-worker.js'] = 1
        validate(self.rows, self.hits, False, True, frame_workers=True)
        self.hits['cross','worker'] = 2
        self.hits['nested','worker'] = 0
        with self.assertRaisesRegex(Failure, 'cross:worker rewrite.*nested:worker rewrite'):
            validate(self.rows, self.hits, False, True, frame_workers=True)

    def test_worker_disagrees_with_page(self):
        self.hits['top','worker_track'] = 1
        with self.assertRaisesRegex(Failure, 'top:worker rewrite'):
            validate(self.rows, self.hits, False, True)

    def test_worker_timeout_is_not_filtering(self):
        self.rows['top'][0]['worker'] = 'timeout'
        with self.assertRaisesRegex(Failure, 'top:worker rewrite'):
            validate(self.rows, self.hits, False, True)

    def test_network_leak_even_if_script_failed(self):
        self.hits['nested','blocked'] = 1
        with self.assertRaisesRegex(Failure, 'nested:leak'):
            validate(self.rows, self.hits, False, True)

    def test_control_failure_is_not_filtering(self):
        self.rows['top'][0]['control'] = ['error',0]
        with self.assertRaisesRegex(Failure, 'top:control'):
            validate(self.rows, self.hits, False, True)

    def test_wrong_child_document(self):
        self.rows['cross'][0]['childDocs']['nested'] = 'same'
        with self.assertRaisesRegex(Failure, 'cross:ownership'):
            validate(self.rows, self.hits, False, True)

    def test_exact_queries_including_disabled_and_worker(self):
        for worker, keep, track in ((False,'keep=2','track=1'), (True,'keep=worker','track=2')):
            original = track+'&'+keep
            self.assertTrue(query_result(original,worker,False)['exact'])
            self.assertTrue(query_result(keep,worker,True)['exact'])
            self.assertFalse(query_result(keep,worker,False)['exact'])
            for wrong in (original,keep+'&'+keep,keep+'&extra=',keep+'&track=', 'keep=1'):
                with self.subTest(query=wrong):
                    self.assertFalse(query_result(wrong,worker,True)['exact'])

    def test_frame_query_and_cosmetic_exception_are_mandatory(self):
        for field, bad in [('rewrite',{'exact':False,'track':False}), ('elements',[True,True,True])]:
            row = self.rows['nested'][0]
            original = row[field]
            row[field] = bad
            with self.subTest(field=field), self.assertRaisesRegex(Failure,'nested:'):
                validate(self.rows,self.hits,False,True)
            row[field] = original


class FilterComparisonTest(unittest.TestCase):
    def setUp(self):
        self.entries = [dict(id='frame',target='matrix',coverage='device_checked',
                            requiresEvidence=['allow'],related=['disabled']),
                        dict(id='allow',target='subscription',coverage='device_checked'),
                        dict(id='external',target='other',coverage='uncovered')]
        self.old = dict(results=[dict(id='frame',status='passed'),dict(id='allow',status='passed'),
                                 dict(id='external',status='skipped')])
        self.summary = {key:dict(status='pass') for key in ('matrix','subscription','disabled')}
        self.cleanup = [dict(case=key,status='pass') for key in self.summary]
        self.events = [dict(action='execution',legacy=row['id'],case=row['target'],count=1,ok=True)
                       for row in self.entries[:2]]

    def compare(self):
        return compare_filters(self.entries,self.old,self.summary,self.events,self.cleanup)

    def test_missing_or_repeated_fetch_cannot_prove_frame_network(self):
        self.assertEqual(set(self.compare()),{'frame','allow'})
        self.assertTrue(self.compare()['frame']['matched'])
        fetch = self.events.pop()
        self.assertFalse(self.compare()['frame']['matched'])
        self.events.extend([fetch,fetch])
        self.assertFalse(self.compare()['frame']['matched'])

    def test_related_case_and_cleanup_are_required(self):
        self.cleanup.pop()
        self.assertFalse(self.compare()['frame']['matched'])
        self.cleanup.append(dict(case='disabled',status='fail'))
        with self.assertRaises(ValueError):
            self.compare()

    def test_legacy_skip_or_missing_case_cannot_pass(self):
        self.old['results'][0]['status'] = 'skipped'
        self.assertFalse(self.compare()['frame']['matched'])
        self.old['results'].pop(0)
        with self.assertRaises(ValueError):
            self.compare()
