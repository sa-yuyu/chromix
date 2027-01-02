from collections import Counter
from contextlib import ExitStack
from http.client import HTTPConnection
import json
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
from urllib.parse import urlsplit

from regression.compatibility import run, validate
from regression.runner import BETA, STABLE, Failure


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
        for i in (2, 3):
            for change in ({'restored':False}, {'doc':3}, {'old':'none'}, {'value':'stale'}):
                changed = rows.copy()
                changed[i] = (rows[i][0], dict(rows[i][1], **change))
                with self.subTest(i=i, change=change), self.assertRaises(Failure):
                    validate('cross_history', Counter('ab'), changed)
        with self.assertRaises(Failure):
            validate('cross_history', Counter('abb'), rows)

    def test_local_echo_does_not_prove_remote_update(self):
        rows = [('a',dict(stage='reader',doc=1,value='ping',changes=[[None,'ping',False],['ping','ack',False]])),
                ('b',dict(stage='writer',doc=2,value='ack',changes=[[None,'ping',False],['ping','ack',True]]))]
        with self.assertRaises(Failure):
            validate('sync', Counter('ab'), rows)

    def test_sync_preserves_listener_order_independent_of_report_arrival(self):
        reader = ('a', dict(stage='reader', doc=1, value='ping', changes=[[None,'ping',True],['ping','ack',False]]))
        writer = ('b', dict(stage='writer', doc=2, value='ack', changes=[[None,'ping',False],['ping','ack',True]]))
        validate('sync', Counter('ab'), [writer, reader])
        events = writer[1]['changes']
        for changes in (events[::-1], events[:1], events + events[1:]):
            with self.subTest(changes=changes), self.assertRaisesRegex(Failure, 'remote listener mismatch'):
                validate('sync', Counter('ab'), [reader, ('b', dict(writer[1], changes=changes))])

    def test_fallback_needs_page_control_and_successful_content_opener(self):
        rows = [('a', dict(stage='a', doc=1, realm='page', ok=True)),
                ('b', dict(stage='b', doc=2, realm='content', ok=True))]
        validate('fallback', Counter('ab'), rows)
        for i, wrong in enumerate(('content', 'page')):
            for change in ({'realm':wrong}, {'ok':False}, {'ok':1}, {'doc':rows[1-i][1]['doc']}):
                changed = rows.copy()
                changed[i] = (rows[i][0], dict(rows[i][1], **change))
                with self.subTest(i=i, change=change), self.assertRaises(Failure):
                    validate('fallback', Counter('ab'), changed)

    def test_restart_with_fresh_store_fails(self):
        rows = [(key,dict(stage=key,doc=i,old='none',value=key)) for i,key in enumerate('ab',1)]
        with self.assertRaises(Failure):
            validate('restart', Counter('ab'), rows)


class CompatibilityFixtureTest(unittest.TestCase):
    """Exercise the loopback site and cleanup with a simulated browser and device."""

    def exercise(self, kind, package, *, foreground=None, missing_show=False, wrong_tab=False):
        urls, tabs = {}, {'other': 'http://127.0.0.1/other/a'}
        events = Mock()

        def prepare(ctx, fixtures, filtering):
            self.assertEqual(package, ctx.chrome_package)
            self.assertFalse(filtering)
            [(name, source)] = fixtures
            self.assertEqual(kind, name)
            a, b = [line.split()[2] for line in source.splitlines() if line.startswith('// @include ')]
            self.assertRegex(a, r'^http://127\.0\.0\.1:\d+/[0-9a-f]{32}/a$')
            host = 'localhost' if kind == 'cross_history' else '127.0.0.1'
            self.assertEqual(a[:-1].replace('127.0.0.1', host) + 'b', b)
            urls.update(a=a, b=b)
            return '123', 800, 1200, query

        def query(path):
            if path == 'list':
                return json.dumps([dict(id=k, type='page', url=v) for k,v in tabs.items()])
            del tabs[path.removeprefix('close/')]

        def send(role, endpoint='', **data):
            url = urlsplit(urls[role])
            conn = HTTPConnection('127.0.0.1', url.port, timeout=2)
            try:
                conn.request('POST' if endpoint else 'GET', url.path[:-1]+endpoint+role,
                             json.dumps(data) if endpoint else None, {'Host': url.netloc})
                reply = conn.getresponse()
                self.assertEqual(204 if endpoint else 200, reply.status)
                reply.read()
            finally:
                conn.close()

        def adb(*args):
            if args[:2] == ('reverse', 'tcp:0'):
                return args[2].split(':')[1]
            if args[:2] == ('reverse', '--remove'):
                return
            if args in [('shell', 'pidof', '-s', package), ('shell', 'pidof -s '+package+' || true')]:
                return '123'
            if args[1].startswith('dumpsys activity'):
                return foreground or 'mResumedActivity: ActivityRecord{123 u0 '+package+'/.Main t1}'
            if args[:3] == ('shell','am','start'):
                self.assertEqual((urls['a'], '-p', package), args[-3:])
                if kind == 'cross_history':
                    for i, stage in enumerate(('a','b','back','forward')):
                        role = 'ab'[i % 2]
                        tabs['history'] = urls['a'] if wrong_tab else urls[role]
                        if i < 2:
                            send(role)
                        if not missing_show or i != 2:
                            send(role, 'show/', phase='initial' if i < 2 else 'restored')
                        send(role, 'result/', stage=stage, doc=1+i%2, old='none' if i < 2 else role,
                             value=stage, restored=i >= 2)
                    return
                role = 'a'
            else:
                self.assertEqual(('shell','input','tap','400','600'), args)
                self.assertIsNone(foreground, 'unexpected tap')
                role = 'b'
            tabs[role] = urls['a'] if wrong_tab else urls[role]
            send(role)
            send(role, 'result/', stage=role, doc=1 if role == 'a' else 2,
                 realm='page' if role == 'a' else 'content', ok=True)

        with patch('test_cold_start.adb', side_effect=adb), \
                patch('regression.compatibility.prepare_browser', prepare), ExitStack() as stack:
            stack.callback(lambda: self.assertEqual(['other'], list(tabs)))
            ctx = SimpleNamespace(chrome_package=package, event=events,
                                  defer=lambda name, func, *args: stack.callback(func, *args))
            run(ctx, kind)
        self.assertEqual('compatibility', events.call_args.args[0])
        return events.call_args.kwargs

    def test_right_tab_count_with_wrong_fixture_url_fails(self):
        for kind in ('cross_history', 'fallback'):
            with self.subTest(kind=kind), self.assertRaisesRegex(Failure, 'unexpected fixture tabs'):
                self.exercise(kind, BETA, wrong_tab=True)

    def test_history_requires_independent_pageshow_and_script_results(self):
        for package in (STABLE, BETA):
            with self.subTest(package=package):
                event = self.exercise('cross_history', package)
                self.assertEqual(2, event['persisted'])
                self.assertEqual([('a', False), ('b', False), ('a', True), ('b', True)], event['lifecycle'])
        with self.assertRaisesRegex(Failure, 'independent pageshow'):
            self.exercise('cross_history', BETA, missing_show=True)

    def test_only_tap_the_selected_browser(self):
        for package in (STABLE, BETA):
            with self.subTest(package=package):
                self.assertEqual(['page','content'], self.exercise('fallback', package)['realms'])
        for resumed in (STABLE+'/.Main', 'other.'+BETA+'/.Main', BETA+'/.Main\n  '+STABLE+'/.Main'):
            with self.subTest(resumed=resumed), self.assertRaisesRegex(Failure, 'foreground opener'):
                self.exercise('fallback', BETA, foreground='mResumedActivity: '+resumed)
