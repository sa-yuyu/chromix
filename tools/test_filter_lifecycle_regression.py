from collections import Counter
import unittest

from regression.filter_lifecycle import DOCS, verify, verify_bridge, verify_cancellations
from regression.runner import Failure


class FilterLifecycleTest(unittest.TestCase):
    def setUp(self):
        self.docs = {k:dict(doc=str(k),early=True,excepted=True,initial=1,final=1) for k in DOCS}
        self.churn = Counter(range(8))
        self.finish = dict(doc=self.docs[0,'top']['doc'],result='keep=2',final=1,loaded=list(reversed(range(8))))
        self.events = [dict(i=i,outcome='aborted') for i in range(8)]
        self.validate()

    def validate(self):
        verify(self.docs,Counter(DOCS),self.churn,self.finish,True)

    def test_late_duplicate_scriptlet_is_rejected(self):
        self.docs[2,'nested']['final']=2
        with self.assertRaisesRegex(Failure,'execution mismatch'):
            self.validate()

    def test_replayed_first_generation_is_rejected(self):
        self.docs[2,'cross']=self.docs[1,'cross']
        with self.assertRaisesRegex(Failure,'reused document'):
            self.validate()

    def test_duplicate_cannot_replace_missing_short_lived_frame(self):
        self.churn[7]=0
        self.churn[1]=2
        with self.assertRaisesRegex(Failure,'short-lived'):
            self.validate()

    def test_lost_filter_after_churn_is_rejected(self):
        self.finish['result']='track=1&keep=2'
        with self.assertRaisesRegex(Failure,'post-churn'):
            self.validate()

    def test_get_alone_does_not_prove_load(self):
        self.finish['loaded'][-1] = 1
        with self.assertRaisesRegex(Failure,'load mismatch'):
            self.validate()

    def test_cancellation_needs_both_server_and_cdp(self):
        verify_cancellations(self.churn,self.events[::-1])
        with self.assertRaisesRegex(Failure,'GET mismatch'):
            verify_cancellations(Counter(range(7)),self.events)
        for rows in (self.events[:-1],self.events[:-1]+self.events[:1],self.events+self.events[:1]):
            with self.assertRaisesRegex(Failure,'CDP request'):
                verify_cancellations(self.churn,rows)

    def test_other_outcomes_are_not_cancellations(self):
        for row in (dict(i=7),dict(i=7,outcome='finished'),dict(i=7,outcome='other-error')):
            with self.assertRaisesRegex(Failure,'expected cancellation'):
                verify_cancellations(self.churn,self.events[:-1]+[row])

    def test_page_evidence_depends_on_filter_and_capability(self):
        delta = dict(inherited=4, pageSeeded=0, pageSkipped=0)
        verify_bridge(delta, True, False)
        verify_bridge(delta, False, True)
        with self.assertRaisesRegex(Failure, 'incomplete Page'):
            verify_bridge(delta, True, True)
        delta['pageSeeded'] = 4
        verify_bridge(delta, True, True)
        with self.assertRaisesRegex(Failure, 'filtering off'):
            verify_bridge(delta, False, True)
        delta.update(inherited=5, pageSkipped=1)
        with self.assertRaisesRegex(Failure, 'incomplete Page'):
            verify_bridge(delta, True, True)
