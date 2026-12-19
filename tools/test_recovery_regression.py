from pathlib import Path
import json
import os
import signal
import tempfile
from types import SimpleNamespace
import unittest
from contextlib import redirect_stdout
from io import StringIO

from regression.runner import Failure, Uncovered, run_plan
from regression.plan import Case, discover, select
from regression.recovery import State, validate
from regression.pages import PageLedger


class RecoveryTests(unittest.TestCase):
    def test_no_legacy_or_invasive_tests_in_normal_run(self):
        catalog = discover()
        for mode in ['regression', 'check']:
            cases = select(catalog, mode, paths=['unknown'] if mode == 'check' else None)
            self.assertFalse(any(set(c.tags) & {'comparison','stress-control','recovery','fault','boundary'} for c,_ in cases))
            self.assertIn('tabs.pages.filter', [c.id for c,_ in cases])
        with self.assertRaises(ValueError):
            select(catalog, 'check', tag='comparison')

    def test_threshold_and_wrong_service(self):
        for n in (31,32,33):
            old = State(n,n,1,10,11)
            validate(old, State(n,n,1,0,11), 'script', 'closed')
            validate(old, State(n,n,1,20 if n==31 else 0,11), 'script', 'hidden')
            validate(old, State(n,n,0,20,11), 'script', 'visible')
            validate(old, State(n,n,1,10,21), 'filter', 'hidden')
            validate(old, State(n,n,1,20 if n == 31 else 0,21), 'both', 'hidden')
            for missing in (0, 11):
                with self.assertRaises(Failure):
                    validate(old, State(n,n,1,10,missing), 'filter', 'hidden')
            with self.assertRaises(Failure):
                validate(old, State(n,n,0,20,11), 'both', 'visible')
            with self.assertRaises(Failure):
                validate(old, State(n,n,1,10,0), 'script', 'closed')
            with self.assertRaises(Uncovered):
                State(n,n+1,1,10,11).require(n,True)

    def test_missing_tail_duplicate_and_failed_sample(self):
        with tempfile.TemporaryDirectory() as root:
            ctx = SimpleNamespace(folder=Path(root),case=SimpleNamespace(id='tabs.example.pressure'))
            ledger = PageLedger(ctx, 106, True)
            self.assertEqual(len(ledger.samples),19)
            for n in range(1,91):
                ledger.mark(n,'pass',ms={'xhr':n},sampled=n in ledger.samples)
            with self.assertRaises(Failure):
                ledger.mark(90,'pass',ms={},sampled=False)
            with self.assertRaises(Failure):
                ledger.mark(106,'pass',ms={},sampled=False)
            with self.assertRaises(Failure):
                ledger.verify()
            data = json.loads(ledger.path.read_text())
            self.assertEqual(data['passed'],90)
            self.assertEqual(data['pages'][90]['status'],'uncovered')
            self.assertEqual(data['timings']['xhr']['p95'],86)

    def test_term_preserves_denominator_and_cleanup(self):
        done = []
        def stop(ctx):
            ctx.defer('cleanup', done.append, True)
            os.kill(os.getpid(),signal.SIGTERM)
        with tempfile.TemporaryDirectory() as root, redirect_stdout(StringIO()):
            path = Path(root) / 'terminated'
            selected = [
                (Case(f'host.signal.{name}', name, (), (), 5), 'SIGTERM test')
                for name in ('first', 'second')
            ]
            self.assertNotEqual(run_plan(selected,None,path,stop),0)
            self.assertEqual(done,[True])
            self.assertEqual([v['status'] for v in json.loads((path/'summary.json').read_text()).values()],
                             ['cancelled','uncovered'])


class ReplayTests(unittest.TestCase):
    def setUp(self):
        from regression.recovery_report import SAMPLES
        self.events = [dict(action='start')]
        for page in (1,2):
            for stage in ('baseline','closed','hidden','visible'):
                self.events.append(dict(action='connection',page=page,stage=stage,scripts=32,filters=32,
                                        hidden=int(stage!='visible'),script=7,
                                        filter={'baseline':1,'hidden':2,'visible':2}.get(stage,0)))
        for page,offset in SAMPLES:
            self.events.extend([dict(action='resources',page=page,offset=offset,same_document=True,
                                     resources=dict(control=[1,1,'load'],admanager=[0,0,'error']),echo=1,xhr=True),
                                dict(action='return',page=page,offset=offset,status='pass')])
        self.events.append(dict(action='end',status='pass'))

    def replay(self):
        from regression.recovery_report import summarize
        return summarize('tabs.recovery.filter_32',self.events,'pass',[dict(status='pass')])

    def test_missing_first_or_duplicate_cannot_be_replaced_by_later_success(self):
        self.assertEqual(self.replay()['status'],'pass')
        first = self.events.pop(9)
        self.assertEqual(self.replay()['received'],9)
        self.events.extend([first,first])
        self.assertEqual(self.replay()['status'],'fail')

    def test_leak_and_wrong_document_override_pass(self):
        self.events[9]['resources']['admanager']=[1,1,'load']
        self.assertEqual(self.replay()['status'],'fail')
        self.assertEqual(self.replay()['gm_ok'],10)
        self.events[9]['resources']['admanager']=[0,0,'error']
        self.events[9]['same_document']=False
        self.assertEqual(self.replay()['status'],'fail')

    def test_wrong_counts_and_wrong_generation(self):
        self.events[4]['filter']=1
        self.assertFalse(self.replay()['checks']['connections'])
        self.events[4]['filter']=2
        self.events[1]['filters']=31
        self.assertFalse(self.replay()['checks']['connections'])
