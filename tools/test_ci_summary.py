import contextlib
from io import StringIO
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from regression import ci


class CiSummaryTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)

    def test_failure_preserves_counts_and_omits_diagnostics(self):
        (self.folder / 'TEST-a.xml').write_text(
            '<testsuite tests="5" failures="1" errors="1" skipped="1"><system-out>private</system-out></testsuite>')
        (self.folder / 'TEST-b.xml').write_text('<testsuite tests="2"/>')
        report, valid = ci.summary(dict(CI_PYTHON='success', CI_PYTHON_COUNTS='[3,0,1]',
                                        CI_ANDROID='failure', CI_APK='skipped'), self.folder)
        self.assertFalse(valid)
        self.assertIn('| Python | 3 | 0 | 1 |', report)
        self.assertIn('| JVM | 4 | 2 | 1 |', report)
        self.assertIn('| APK libraries, scripts and licenses | Not run |', report)
        self.assertNotIn('private', report)

    def test_skipped_step_ignores_stale_results_and_missing_evidence_fails(self):
        path = self.folder / 'TEST-a.xml'
        path.write_text('<testsuite tests="10"/>')
        report, _ = ci.summary(dict(CI_ANDROID='skipped'), self.folder)
        self.assertIn('| JVM | Not run |', report)
        path.unlink()
        for xml in [None, '<broken', '<testsuite tests="1" skipped="2"/>']:
            if xml:
                path.write_text(xml)
            report, valid = ci.summary(dict(CI_ANDROID='success'), self.folder)
            self.assertFalse(valid)
            self.assertIn('No valid report', report)

    def test_python_step_counts_each_failed_method_once_and_returns_failure(self):
        class Example(unittest.TestCase):
            def test_bad(self):
                for i in range(2):
                    with self.subTest(i=i):
                        self.fail()

            def test_skipped(self):
                self.skipTest('fixture absent')

        out = self.folder / 'counts'
        suite = unittest.defaultTestLoader.loadTestsFromTestCase(Example)
        with patch.object(unittest.defaultTestLoader, 'discover', return_value=suite), \
                patch.dict(ci.os.environ, GITHUB_OUTPUT=str(out)), contextlib.redirect_stderr(StringIO()):
            self.assertEqual(ci.run_python_tests(), 1)
        self.assertEqual(json.loads(out.read_text().removeprefix('counts=')), [0, 1, 1])

    def test_all_skipped_python_run_fails(self):
        class Example(unittest.TestCase):
            def test_unavailable(self):
                self.skipTest('fixture absent')

        suite = unittest.defaultTestLoader.loadTestsFromTestCase(Example)
        with patch.object(unittest.defaultTestLoader, 'discover', return_value=suite), \
                patch.dict(ci.os.environ, GITHUB_OUTPUT=''), contextlib.redirect_stderr(StringIO()):
            self.assertEqual(1, ci.run_python_tests())

    def test_required_steps_and_nonempty_execution(self):
        states = dict.fromkeys(('CI_GM', 'CI_JS', 'CI_CHROME', 'CI_PYTHON', 'CI_DOCS', 'CI_INVENTORY',
                                'CI_RUST', 'CI_ANDROID', 'CI_APK'), 'success')
        states['CI_PYTHON_COUNTS'] = '[1,0,1]'
        path = self.folder / 'TEST-a.xml'
        path.write_text('<testsuite tests="2" skipped="1"/>')
        self.assertTrue(ci.summary(states, self.folder)[1])
        for key in ('CI_ANDROID', 'CI_GM', 'CI_JS', 'CI_CHROME', 'CI_APK', 'CI_PYTHON'):
            with self.subTest(step=key):
                self.assertFalse(ci.summary(dict(states, **{key: 'skipped'}), self.folder)[1])
        report, valid = ci.summary(dict(states, CI_CHROME='failure'), self.folder)
        self.assertFalse(valid)
        self.assertIn('| GM runtime generation | Passed |', report)
        self.assertIn('| Node.js VM and GM | Passed |', report)
        self.assertIn('| Desktop Chrome | Failed |', report)
        report, valid = ci.summary(dict(states, CI_PYTHON_COUNTS='[0,0,2]'), self.folder)
        self.assertFalse(valid)
        self.assertIn('| Python | 0 | 0 | 2 |', report)
        path.write_text('<testsuite tests="2" skipped="2"/>')
        report, valid = ci.summary(states, self.folder)
        self.assertFalse(valid)
        self.assertIn('| JVM | 0 | 0 | 2 |', report)
