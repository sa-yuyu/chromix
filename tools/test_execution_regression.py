import unittest
from regression.execution import CASES, validate
from regression.runner import Failure


class ExecutionEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.expected = CASES['strict']
        self.rows = [dict(id=k, ok=True, realm='content' if k.endswith('_content') else 'page')
                     for k in self.expected]
        self.report = dict(page='strict',visible=True,site=True,csp=True,records=self.rows)

    def test_injection_missing(self):
        self.rows.pop()
        with self.assertRaisesRegex(Failure, 'missing'):
            validate('strict', self.report, self.expected)

    def test_duplicated_execution(self):
        self.rows.append(self.rows[0])
        with self.assertRaisesRegex(Failure, 'repeated'):
            validate('strict', self.report, self.expected)

    def test_wrong_document(self):
        self.report['page'] = 'normal'
        with self.assertRaisesRegex(Failure, 'wrong page'):
            validate('strict', self.report, self.expected)

    def test_strict_control_failed(self):
        self.report['csp'] = False
        with self.assertRaisesRegex(Failure, 'CSP'):
            validate('strict', self.report, self.expected)

    def test_no_success_without_api_assertion(self):
        validate('strict', self.report, self.expected)
        self.rows[0]['ok'] = False
        with self.assertRaisesRegex(Failure, 'assertion'):
            validate('strict', self.report, self.expected)
