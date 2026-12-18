from collections import Counter
import unittest

from regression.boundaries import validate
from regression.runner import Failure


class BoundaryEvidenceTest(unittest.TestCase):
    def test_timeout_requires_real_interruption_and_one_terminal_event(self):
        rows = [{'events':['timeout','end'], 'settled':False}]
        counts = Counter(('timeout','slow'))
        validate('timeout',counts,rows,True)
        for seen, evidence, closed in [(counts,rows,False), (Counter(('timeout',)),rows,True),
                                       (counts,rows*2,True), (counts,[dict(rows[0],settled=True)],True),
                                       (counts,[dict(rows[0],events=['error','end'])],True)]:
            with self.assertRaises(Failure):
                validate('timeout',seen,evidence,closed)

    def test_cookie_denial_without_successful_control_is_not_coverage(self):
        evidence = dict(control=False,read=True,write=True,remove=True,unchanged=True,cleaned=True)
        with self.assertRaises(Failure):
            validate('scope',Counter(['scope']),[evidence],False)

    def test_loaded_elements_without_policy_control_fail(self):
        evidence = dict(script=True,style=True,executed=True,applied=True,denied=False,attached=True,inlineStyle=False)
        with self.assertRaises(Failure):
            validate('csp',Counter(['csp','allowed.js','allowed.css']),[evidence],False)

    def test_missing_or_applied_inline_style_cannot_pass_strict_policy(self):
        evidence = dict(script=True,style=True,executed=True,applied=True,denied=True,attached=True)
        for row in (evidence,dict(evidence,inlineStyle=True)):
            with self.assertRaises(Failure):
                validate('csp',Counter(['csp','allowed.js','allowed.css']),[row],False)
