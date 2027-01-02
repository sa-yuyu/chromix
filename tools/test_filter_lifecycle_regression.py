from collections import Counter
import unittest
from unittest.mock import Mock, call, patch

from regression import filter_lifecycle
from regression.filter_lifecycle import DOCS, verify, verify_bridge, verify_cancellations
from regression.runner import Blocked, Failure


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

    def test_document_failure_still_checks_release_and_remains_a_failure(self):
        self.docs[1,'nested']['early'] = False
        ctx, retire = Mock(), Mock()
        state = Mock(side_effect=['live:3', 'released:3'])
        with patch.object(filter_lifecycle.time, 'sleep') as sleep:
            with self.assertRaisesRegex(Failure, '1 nested early/exception/execution mismatch'):
                with filter_lifecycle.verify_release(ctx, retire, state, True, 3):
                    self.validate()
        retire.assert_called_once_with()
        sleep.assert_called_once_with(.1)
        self.assertEqual(ctx.event.call_args_list, [
            call('lifecycle_error', stage='documents', detail='1 nested early/exception/execution mismatch'),
            call('released', state='released:3')])

    def test_release_timeout_keeps_both_failures_in_order(self):
        self.docs[1,'cross']['final'] = 2
        ctx = Mock()
        with patch.object(filter_lifecycle.time, 'monotonic', side_effect=[1, 8.1]):
            with self.assertRaisesRegex(Failure, '1 cross .*mismatch.*connection not released') as caught:
                with filter_lifecycle.verify_release(ctx, Mock(), lambda: 'released:2', True, 3):
                    self.validate()
        self.assertIsInstance(caught.exception.__cause__, Failure)
        self.assertEqual([event.kwargs['stage'] for event in ctx.event.call_args_list], ['documents','release'])

    def test_disabled_requires_original_absent_state(self):
        ctx = Mock()
        with filter_lifecycle.verify_release(ctx, Mock(), lambda: 'absent:4', False, 4):
            pass
        ctx.event.assert_called_once_with('released', state='absent:4')
        with patch.object(filter_lifecycle.time, 'monotonic', side_effect=[1, 8.1]):
            with self.assertRaisesRegex(Failure, 'connection not released'):
                with filter_lifecycle.verify_release(ctx, Mock(), lambda: 'released:4', False, 4):
                    pass

    def test_lost_identity_during_retirement_stops_probe_without_raw_output(self):
        ctx, state = Mock(), Mock()
        retire = Mock(side_effect=Blocked('identity changed'))
        with self.assertRaises(Blocked):
            with filter_lifecycle.verify_release(ctx, retire, state, True, 0):
                raise Failure('original failure')
        state.assert_not_called()
        self.assertEqual(ctx.event.call_args_list, [
            call('lifecycle_error', stage='documents', detail='original failure'),
            call('lifecycle_error', stage='release', detail='Blocked')])

    def test_interruption_and_case_deadline_do_not_start_another_check(self):
        for error in (KeyboardInterrupt, TimeoutError, Blocked):
            retire, state = Mock(), Mock()
            with self.subTest(error=error), self.assertRaises(error):
                with filter_lifecycle.verify_release(Mock(), retire, state, True, 0):
                    raise error()
            retire.assert_not_called()
            state.assert_not_called()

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
