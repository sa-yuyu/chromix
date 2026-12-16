from collections import Counter
import unittest

from regression.runner import Failure
from regression.subscriptions import Fixture, ROLES, verify_lists, verify_records


class SubscriptionEvidenceTest(unittest.TestCase):
    def setUp(self):
        fixture = Fixture('a'*32)
        fixture.root='http://127.0.0.1:12345/'+fixture.prefix
        for step in range(8):
            fixture.rules('root.txt','"parent-v1"' if step else '')
            if step < 4:
                fixture.rules('child.txt',['','"child-v1"','"child-v2"','"child-v2"'][step])
            if step == 6:
                fixture.rules('redirect.txt','')
            if step == 7:
                for depth in range(8):
                    fixture.rules(f'depth{depth}.txt','')
        self.trace=fixture.trace
        self.hits=Counter((role,name) for role in ROLES for name in ('page','allowed','exception','blocked'))
        self.hits['top','blocked-v1'] = 1
        self.records='4:4:4:1:2:1:4:4:4'
        verify_lists(self.trace)
        verify_records(self.hits,self.records)

    def test_unexpected_download_or_missing_validator(self):
        for path in ('inactive.txt','escape.txt','secret.txt','depth8.txt','root.txt'):
            with self.subTest(path=path), self.assertRaises(Failure):
                verify_lists(self.trace+[(path,'',200)])
        for index in (2,3,5,7):
            changed=self.trace.copy()
            name,_,status=changed[index]
            changed[index]=(name,'',status)
            with self.subTest(index=index), self.assertRaises(Failure):
                verify_lists(changed)

    def test_counts_alone_do_not_prove_source_or_frame(self):
        for wrong in ('4:4:4:1:1:2:4:4:4','4:4:4:1:2:1:4:3:4','4:4:4:1:2:1:4:4:3','3:4:4:1:2:1:4:4:4'):
            with self.subTest(wrong=wrong), self.assertRaises(Failure):
                verify_records(self.hits,wrong)

    def test_page_claim_cannot_hide_server_leak_or_failed_control(self):
        with self.assertRaises(Failure):
            verify_records(self.hits+Counter({('cross','frame-blocked'):1}),self.records)
        del self.hits['nested','exception']
        with self.assertRaises(Failure):
            verify_records(self.hits,self.records)

    def test_removed_rule_must_reach_server_exactly_once(self):
        for count in (0, 2):
            self.hits['top','blocked-v1'] = count
            with self.subTest(count=count), self.assertRaises(Failure):
                verify_records(self.hits,self.records)
