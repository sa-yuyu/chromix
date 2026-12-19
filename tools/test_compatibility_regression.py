from collections import Counter
import unittest

from regression.compatibility import validate
from regression.runner import Failure


class CompatibilityEvidenceTest(unittest.TestCase):
    def test_late_resync_cannot_mask_stale_first_reads_or_a_missed_deletion(self):
        saved = ('a', dict(stage='saved', doc=1, counter=10))
        result = dict(stage='incremented', doc=2, first=10, value=10, removed=False, counter=11,
                      keys=['counter', 'keep', 'moved'], moved='新值', keep='stable')
        validate('value_navigation', Counter('ab'), [saved, ('b', result)])
        for change in ({'first': 0}, {'value': 0}, {'removed': True}, {'counter': 1},
                       {'keys': ['counter', 'moved', 'keep']}, {'moved': 'old'}, {'keep': None}):
            with self.subTest(change=change), self.assertRaises(Failure):
                validate('value_navigation', Counter('ab'), [saved, ('b', dict(result, **change))])

    def test_both_history_directions_require_original_documents(self):
        rows = [(role, dict(doc=doc, stage=stage, old=old, restored=restored, value=stage))
                for role,doc,stage,old,restored in [('a',1,'a','none',False), ('b',2,'b','none',False),
                                                   ('a',1,'back','a',True), ('b',2,'forward','b',True)]]
        validate('cross_history', Counter('ab'), rows)
        for change in ({'restored':False}, {'doc':3}, {'old':'none'}):
            with self.assertRaises(Failure):
                validate('cross_history', Counter('ab'), rows[:-1]+[('b',dict(rows[-1][1], **change))])
        with self.assertRaises(Failure):
            validate('cross_history', Counter('abb'), rows)

    def test_local_echo_does_not_prove_remote_update(self):
        rows = [('a',dict(stage='reader',doc=1,value='ping',changes=[[None,'ping',False],['ping','ack',False]])),
                ('b',dict(stage='writer',doc=2,value='ack',changes=[[None,'ping',False],['ping','ack',True]]))]
        with self.assertRaises(Failure):
            validate('sync', Counter('ab'), rows)

    def test_page_success_is_not_content_fallback(self):
        rows = [(key,dict(stage=key,doc=i,realm='page',ok=True)) for i,key in enumerate('ab',1)]
        with self.assertRaises(Failure):
            validate('fallback', Counter('ab'), rows)

    def test_restart_with_fresh_store_fails(self):
        rows = [(key,dict(stage=key,doc=i,old='none',value=key)) for i,key in enumerate('ab',1)]
        with self.assertRaises(Failure):
            validate('restart', Counter('ab'), rows)
