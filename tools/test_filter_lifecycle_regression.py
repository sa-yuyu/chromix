from collections import Counter
import unittest

from regression.filter_lifecycle import DOCS, verify
from regression.runner import Failure


class FilterLifecycleTest(unittest.TestCase):
    def setUp(self):
        self.docs = {k:dict(doc=str(k),early=True,excepted=True,initial=1,final=1) for k in DOCS}
        self.churn = Counter(range(8))
        self.finish = dict(doc=self.docs[0,'top']['doc'],result='keep=2',final=1)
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
