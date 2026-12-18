import contextlib
from io import StringIO
import json
from pathlib import Path
import tempfile
import unittest

from regression.plan import discover, select
from regression.runner import run_plan
from regression.pages import Evidence, Failure


class Regression(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.group = self.root / 'demo'
        self.group.mkdir()
        self.add('first')
        self.add('second', depends=['demo.sample.first'])

    def add(self, name, **attrs):
        path = self.group / ('test_' + name + '.py')
        path.write_text(f'''raise RuntimeError('preview must not execute module code')
@case(id="demo.sample.{name}", name="example", tags=["sample"], requires=[], timeout=5,
      depends={attrs.get('depends', [])!r}, aliases={attrs.get('aliases', [])!r})
def test_example(ctx): pass
''')
        return path

    def test_collect_without_import_and_resolve_dependencies(self):
        catalog = discover(self.root)
        for mode, target in [('case','demo.sample.second'),('suite','demo'),('regression',None)]:
            self.assertEqual([c.id for c,_ in select(catalog,mode,target)], list(catalog))
        self.assertEqual(len(select(catalog,'check',paths=['unmapped.file'])),2)
        with self.assertRaises(ValueError):
            select(catalog,'suite','missing')

    def test_opener_is_explicit_and_retains_both_navigation_paths(self):
        catalog = discover()
        special = {c.id for c, _ in select(catalog, 'check', tag='opener')}
        self.assertTrue({'tabs.newwindow.opener', 'tabs.newwindow.mixed',
                         'scripts.popup.opener', 'gm.popup.continuity'} <= special)
        for mode, kwargs in [('regression', {}), ('suite', {'target': 'tabs'}),
                             ('check', {'paths': ['tools/fixtures/tab-pressure/page.js']})]:
            daily = {c.id for c, _ in select(catalog, mode, **kwargs)}
            self.assertFalse(daily & special)
            self.assertTrue({'tabs.pages.both', 'tabs.pages.filter', 'tabs.pages.neither',
                             'tabs.pages.scripts', 'tabs.pages.isolated', 'tabs.pages.switch'} <= daily)

    def test_merged_pages_keep_explicit_ids_and_tags_without_duplicate_runs(self):
        catalog = discover()
        for old, current, tag in [('tabs.newwindow.noopener', 'tabs.pages.both', 'window'),
                                  ('tabs.return.original', 'tabs.pages.switch', 'return')]:
            self.assertNotIn(old, catalog)
            self.assertEqual(select(catalog, 'case', old), select(catalog, 'case', current))
            self.assertIn(current, {c.id for c, _ in select(catalog, 'check', tag=tag)})

    def test_aliases_must_be_valid_and_unique_across_all_ids(self):
        self.add('first', aliases=['demo.sample.legacy'])
        for alias in ['bad', 'demo.sample.first', 'demo.sample.legacy', 'demo.sample.second']:
            self.add('second', aliases=[alias])
            with self.subTest(alias=alias), self.assertRaises(ValueError):
                discover(self.root)
        self.add('second')
        with self.assertRaises(ValueError):
            select(discover(self.root), 'case', 'demo.sample.unknown')

    def test_invalid_catalog(self):
        bad = self.group/'test_bad.py'
        for source in [self.add('first').read_text(), 'def test_oops(ctx): pass',
                       'def bad(', self.add('second',depends=['demo.sample.second']).read_text()]:
            bad.write_text(source)
            with self.assertRaises((SyntaxError,ValueError)):
                discover(self.root)
        bad.unlink()
        with self.assertRaises(ValueError):
            discover(self.root)
        self.add('second', depends=['demo.sample.absent'])
        with self.assertRaises(ValueError):
            discover(self.root)

    def test_abort_preserves_denominator_and_attempts_all_cleanups(self):
        rows = select(discover(self.root),'regression')
        folder = self.root/'result'
        cleaned = []

        def interrupt(ctx):
            ctx.defer('last', cleaned.append, 1)
            ctx.defer('broken', lambda: 1/0)
            raise KeyboardInterrupt

        with contextlib.redirect_stdout(StringIO()):
            self.assertNotEqual(run_plan(rows,None,folder,interrupt),0)
        self.assertEqual(cleaned,[1])
        result = json.loads((folder/'summary.json').read_text())
        self.assertEqual([r['status'] for r in result.values()],['cancelled','uncovered'])

    def test_control_ad_and_duplicate_evidence(self):
        evidence = Evidence()
        base = dict(doc='doc',key='key',ms=1)
        for kind in ('top','cross','nested'):
            evidence.record((1,'GET',kind))
            evidence.record((1,'load',kind),dict(base,first=0,runs=0))
        for part in ('control','admanager'):
            evidence.record((1,'initial',part),dict(base,count=int(part=='control'),
                            event='load' if part=='control' else 'error'))
        evidence.record((1,'initial','visible'),dict(base,visible=True))
        with self.assertRaises(Failure):
            evidence.check(1,'initial',False,True,0)
        evidence.record((1,'key','control'))
        evidence.check(1,'initial',False,True,0)
        evidence.record((1,'key','admanager'))
        with self.assertRaises(Failure):
            evidence.check(1,'initial',False,True,0)
        evidence.counts[1,'key','admanager']=0
        evidence.record((1,'load','nested'),dict(base,first=0,runs=0))
        with self.assertRaises(Failure):
            evidence.check(1,'initial',False,True,0)

    def test_page_readiness_and_request_are_distinct(self):
        from regression.pages import site
        from http.server import ThreadingHTTPServer
        from urllib.request import urlopen
        import threading
        evidence = Evidence()
        with ThreadingHTTPServer(('127.0.0.1',0),site(evidence,'/run',2)) as server:
            worker = threading.Thread(target=server.serve_forever, args=(0.01,), daemon=True)
            worker.start()
            try:
                for row in [dict(kind='top', phase='paint', hit=True),
                            dict(kind='top', phase='initial', part='control', count=1)]:
                    url = f'http://127.0.0.1:{server.server_port}/run/1/report'
                    with urlopen(url, json.dumps(row).encode(), timeout=2) as response:
                        self.assertEqual(response.status,200)
            finally:
                server.shutdown()
                worker.join(timeout=2)
        self.assertTrue(evidence.replies[1,'paint','top']['hit'])
        self.assertEqual(evidence.replies[1,'initial','control']['count'],1)

    def test_selected_dependencies_and_unknown_changes(self):
        self.add('third')
        cases = discover(self.root)
        selected = select(cases,'check',paths=['tools/regression/suites/demo/test_second.py'])
        self.assertEqual([c.id for c, _ in selected], ['demo.sample.first','demo.sample.second'])
        with self.assertRaises(ValueError):
            select(cases,'check',tag='absent')

    def test_failure_does_not_become_success_when_a_later_probe_passes(self):
        rows = select(discover(self.root),'regression')
        folder = self.root/'failed'
        def fail(ctx):
            raise Failure('sample missing')
        with contextlib.redirect_stdout(StringIO()):
            self.assertEqual(run_plan(rows,None,folder,fail),1)
        result = json.loads((folder/'summary.json').read_text())
        self.assertEqual([r['status'] for r in result.values()], ['fail','uncovered'])

    def test_release_must_match_current_artifact_and_all_checks(self):
        from regression.plan import git
        from regression.release import verify_evidence
        from regression.runner import Uncovered
        import hashlib
        apk = self.root / 'test.apk'
        apk.write_bytes(b'candidate')
        evidence = self.root / 'evidence.json'
        data = dict(commit=git('rev-parse','HEAD').strip(), apk_sha256=hashlib.sha256(apk.read_bytes()).hexdigest(),
                    ci='success', ci_run=1, black_box=[])
        evidence.write_text(json.dumps(data))
        with self.assertRaises(Uncovered):
            verify_evidence(apk,evidence)
        data['black_box'] = [dict(id=k,status='pass',reference='report') for k in
                             ('startup','script_install','filter','download','cleanup')]
        evidence.write_text(json.dumps(data))
        with self.assertRaises(Uncovered):
            verify_evidence(apk,evidence)
        from unittest.mock import patch
        report = self.root / 'report'
        report.write_bytes(b'black-box checks')
        for row in data['black_box']:
            row['sha256'] = hashlib.sha256(report.read_bytes()).hexdigest()
        evidence.write_text(json.dumps(data))
        with patch('regression.release.git', side_effect=[data['commit'], '']):
            verify_evidence(apk,evidence)
        report.write_bytes(b'changed')
        with self.assertRaises(Failure):
            verify_evidence(apk,evidence)
        apk.write_bytes(b'different build')
        with self.assertRaises(Failure):
            verify_evidence(apk,evidence)


class TabClickEvidenceTest(unittest.TestCase):
    def test_switch_requires_stable_focus_on_the_last_document(self):
        sample = Evidence()
        sample.record((4, 'load', 'top'), {'doc':'last'})
        with self.assertRaisesRegex(Failure, 'not observed'):
            sample.wait_foreground(4, wait=0)
        for change in ({'doc':'other'}, {'focus':False}, {'hit':False}, {}):
            sample = Evidence()
            sample.record((4, 'load', 'top'), {'doc':'last'})
            sample.record((4, 'paint', 'top'), dict({'doc':'last', 'focus':True, 'hit':True}, **change))
            if change:
                with self.assertRaisesRegex(Failure, 'not stable'):
                    sample.wait_foreground(4, wait=0)
            else:
                sample.wait_foreground(4, wait=0)

    def test_click_must_be_unique_visible_and_from_source_document(self):
        evidence = Evidence()
        evidence.record((2, 'load', 'top'), {'doc':'original'})
        evidence.record((2, 'paint', 'top'), {'hit':True})
        with self.assertRaisesRegex(Failure, 'click not observed'):
            evidence.check_click(2, wait=0)
        for doc, visible in [('other', True), ('original', False), ('original', True)]:
            sample = Evidence()
            sample.record((2, 'load', 'top'), {'doc':'original'})
            key = 2, 'click', 'top'
            click = {'doc':doc, 'visible':visible}
            sample.record(key, click)
            if doc == 'original' and visible:
                sample.check_click(2, wait=0)
                sample.record(key, click)
            with self.assertRaisesRegex(Failure, 'duplicate or misdirected'):
                sample.check_click(2, wait=0)
