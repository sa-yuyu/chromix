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
from regression.pages import Evidence, PageLedger, recovery_pages, retire_pages


class RecoveryTests(unittest.TestCase):
    def test_late_navigation_does_not_replace_click_evidence(self):
        e = Evidence()
        e.record((1,'load','top'), dict(doc='first'))
        e.record((1,'press','top'), dict(doc='first',visible=True))
        owned = {'next':2}
        pages = [dict(url='about:blank')]
        self.assertEqual(e.navigation_details(2,pages,owned)['navigation'], 'press')
        pages.append(dict(url='next'))
        self.assertEqual(e.navigation_details(2,pages,owned)['navigation'], 'target')
        e.record((2,'GET','top'))
        self.assertEqual(e.navigation_details(2,pages,owned)['navigation'], 'requested')
        with self.assertRaisesRegex(Failure, 'click not observed'):
            e.check_click(1, wait=0)

    def test_reverse_health_is_separate_from_gm(self):
        e = Evidence()
        e.record((1,'initial','visible'), dict(key='probe'))
        e.record((1,'probe','health'))
        e.record((1,'initial','health'), dict(key='probe',ok=True))
        e.record((1,'initial','xhr'), dict(outcome='timeout',ms=3000))
        self.assertEqual(e.xhr_details(1,'initial'), dict(xhr_outcome='timeout',xhr_ms=3000,
                                                       echo=0,health_get=1,health_ok=True))

    def test_cleanup_rechecks_failed_close_and_late_target_without_touching_other_pages(self):
        foreign = [dict(type='page', id='a', url='about:blank'), dict(type='page', id='b', url='other')]
        snapshots = iter([[], ['one'], ['one'], ['two']])
        closed = []
        def query(path, timeout):
            if path == 'list':
                return json.dumps(foreign + [dict(type='page',id=x,url=x) for x in next(snapshots, [])])
            closed.append(path)
            raise OSError()
        retire_pages(query, {'one':1,'two':2}, wait=3)
        self.assertEqual(closed, ['close/one','close/one','close/two'])
        with self.assertRaises(Failure):
            retire_pages(lambda *args: b'broken', {}, wait=.1)

    def test_new_tab_budget_preserves_managed_threshold(self):
        new = dict(type='page', url='chrome-native://newtab/')
        self.assertEqual(recovery_pages(32, [new, dict(type='iframe')]), 31)
        for targets in ([], [new,new], [dict(type='page',url='about:blank')]):
            self.assertEqual(recovery_pages(32, targets), 32)
        with self.assertRaises(Uncovered):
            State(31, 32, 1, 1, 1).require(32, True)

    def test_terminal_xhr_evidence_and_missing_report(self):
        e = Evidence()
        row = dict(doc='a', key='b', ms=12)
        for kind in ('top','cross','nested'):
            e.record((1,'GET',kind))
            e.record((1,'load',kind), dict(row, first=1, runs=1))
        e.record((1,'v1t0','visible'),dict(row,visible=True))
        e.record((1,'v1t0','control'),dict(row,count=1,event='load'))
        e.record((1,'v1t0','admanager'),dict(row,count=0,event='error'))
        e.record((1,'b','control'))
        with self.assertRaisesRegex(Failure, 'missing xhr'):
            e.check(1,'v1t0',True,True,0)
        self.assertEqual(e.xhr_details(1,'v1t0')['xhr_outcome'], 'missing')
        e.record((1,'b','echo'))
        for outcome in ('timeout','abort','error','mismatch','load'):
            key = (1,'v1t0','xhr')
            e.record(key,dict(row, ok=outcome=='load', outcome=outcome))
            self.assertEqual(e.xhr_details(1,'v1t0'), dict(xhr_outcome=outcome,xhr_ms=12,echo=1))
            if outcome == 'load':
                self.assertEqual(e.check(1,'v1t0',True,True,0)['xhr'],12)
            else:
                with self.assertRaisesRegex(Failure, 'xhr '+outcome):
                    e.check(1,'v1t0',True,True,0)
            del e.counts[key], e.replies[key]

    def test_no_legacy_or_invasive_tests_in_normal_run(self):
        catalog = discover()
        for mode in ['regression', 'check']:
            cases = select(catalog, mode, paths=['unknown'] if mode == 'check' else None)
            self.assertFalse(any(set(c.tags) & {'comparison','stress-control','recovery','fault','boundary'} for c,_ in cases))
            self.assertIn('tabs.pages.filter', [c.id for c,_ in cases])
        with self.assertRaises(ValueError):
            select(catalog, 'check', tag='comparison')

    def test_prerender_requires_explicit_selection(self):
        catalog = discover()
        key = 'scripts.documents.prerender'
        for mode, options in [('regression', {}), ('suite', {'target': 'scripts'}),
                              ('check', {'paths': list(catalog[key].paths)})]:
            self.assertNotIn(key, [c.id for c, _ in select(catalog, mode, **options)])
        self.assertEqual([key], [c.id for c, _ in select(catalog, 'check', tag='prerender')])
        self.assertEqual([key], [c.id for c, _ in select(catalog, 'case', target=key)])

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
