from collections import Counter
import unittest

from regression.boundaries import validate
from regression.filter_external import verify
from regression.runner import Failure


def page(stage, doc, **fields):
    return dict(stage=stage,role=stage[0],doc=doc,early=True,opener=False,
                pair=[['load',1],['error',0]],**fields)


class ExternalEvidenceTest(unittest.TestCase):
    def test_history_needs_original_document_and_fresh_request(self):
        rows = [page('afirst','one'),page('bfirst','two'),page('aback','one')]
        hits = Counter(['a','b','afirst/control.js','bfirst/control.js','aback/control.js'])
        verify('history',rows,hits)
        with self.assertRaises(Failure):
            verify('history',rows,hits-Counter(['aback/control.js']))
        with self.assertRaises(Failure):
            verify('history',rows[:2]+[page('aback','another')],hits)

    def test_popup_requires_network_block_and_first_scriptlet(self):
        rows = [page('afirst','one'),dict(page('bfirst','two'),opener=True,runs=[1,1])]
        hits = Counter(['a','b','afirst/control.js','bfirst/control.js'])
        verify('popup',rows,hits)
        for runs in ([0,1],[1,2],None):
            with self.assertRaises(Failure):
                verify('popup',[rows[0],dict(rows[1],runs=runs)],hits)
        with self.assertRaises(Failure):
            verify('popup',rows,hits+Counter(['bfirst/blocked.js']))
        with self.assertRaises(Failure):
            verify('popup',[rows[0],dict(rows[1],early=False)],hits)
        with self.assertRaises(Failure):
            verify('popup',[rows[0],dict(rows[1],opener=False)],hits)

    def test_worker_needs_exact_query_and_matching_server_observation(self):
        hits = Counter(['a','afirst/control.js','service.js','probe/rewrite?keep=2'])
        rows = [page('afirst','one',worker='keep=2')]
        verify('service',rows,hits)
        shared = hits - Counter(['service.js']) + Counter(['shared.js','probe/control.js'])
        samples = [dict(rows[0], imports=[1,0,True])]
        verify('shared',samples,shared)
        with self.assertRaises(Failure):
            verify('shared',samples,shared+Counter(['probe/rewrite?track=1&keep=2']))
        with self.assertRaises(Failure):
            verify('shared',samples,shared+Counter(['probe/blocked.js']))
        with self.assertRaises(Failure):
            verify('shared',[dict(rows[0], imports=[1,1,False])],shared)
        with self.assertRaises(Failure):
            verify('service',rows,hits+Counter(['probe/rewrite?track=1&keep=2']))
        with self.assertRaises(Failure):
            verify('service',[page('afirst','one',worker='timeout')],hits)

    def test_shared_recovery_requires_both_workers_and_single_document(self):
        rows = [page('afirst','one',worker='keep=2',imports=[1,0,True]),
                page('arestored','one',worker='keep=4',imports=[1,0,True],surviving='keep=3')]
        hits = Counter(['a','afirst/control.js','shared.js','fresh.js','probe/control.js','probe/control.js',
                        'probe/rewrite?keep=2','probe/rewrite?keep=3','probe/rewrite?keep=4'])
        verify('reconnect',rows,hits)
        renewed = [rows[0],page('arestored','one',worker='keep=4',imports=[1,0,True])]
        verify('renew',renewed,hits-Counter(['probe/rewrite?keep=3']))
        with self.assertRaises(Failure):
            verify('renew',renewed,hits)
        for change in [dict(doc='other'),dict(worker='timeout'),dict(surviving='track=1&keep=3')]:
            with self.assertRaises(Failure):
                verify('reconnect',[rows[0],dict(rows[1],**change)],hits)
        with self.assertRaises(Failure):
            verify('reconnect',rows,hits-Counter(['probe/rewrite?keep=4']))

    def test_peer_survives_revocation(self):
        hits = Counter(['revoke','peer','slow'])
        rows = [{'peer':['load','end']}]
        validate('revoke',hits,rows,True)
        with self.assertRaises(Failure):
            validate('revoke',hits,rows,False)
        with self.assertRaises(Failure):
            validate('revoke',hits,[{'peer':['abort','end']}],True)
