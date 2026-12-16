from regression.plan import case
from regression.execution import run


@case(id='scripts.execution.normal', name='Early page and content, body and top-level await',
      tags=['execution', 'phase2'], requires=['device', 'chrome', 'debug'], timeout=120,
      paths=['tools/fixtures/userscripts/*', 'tools/regression/execution.py'])
def test_normal(ctx):
    run(ctx, 'normal')


@case(id='scripts.execution.strict', name='Content, page and auto under strict CSP',
      tags=['execution', 'phase2'], requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/fixtures/userscripts/*', 'tools/regression/execution.py'])
def test_csp(ctx):
    run(ctx, 'strict')
