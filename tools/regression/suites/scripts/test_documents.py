from regression.plan import case
from regression.execution import run


@case(id='scripts.documents.frames', name='Userscript document lifecycle: frames',
      tags=['phase2','documents','frames'], requires=['device', 'chrome', 'debug'], timeout=145,
      paths=['tools/fixtures/userscripts/*','tools/regression/execution.py'])
def test_frames(ctx):
    run(ctx, 'frames')


@case(id='scripts.documents.navigation', name='Userscript document lifecycle: navigation',
      tags=['phase2','documents','navigation','followup'], requires=['device', 'chrome', 'debug'], timeout=145,
      paths=['tools/fixtures/userscripts/*','tools/regression/execution.py'])
def test_navigation(ctx):
    run(ctx, 'navigation')


@case(id='scripts.documents.history', name='Userscript document lifecycle: history',
      tags=['phase2','documents','history'], requires=['device', 'chrome', 'debug'], timeout=145,
      paths=['tools/fixtures/userscripts/*','tools/regression/execution.py'])
def test_history(ctx):
    run(ctx, 'history')


@case(id='scripts.documents.churn', name='Userscript document lifecycle: churn',
      tags=['phase2','documents','followup','dual_chrome'], requires=['device', 'chrome', 'debug'], timeout=145,
      paths=['tools/fixtures/userscripts/*','tools/regression/execution.py'])
def test_churn(ctx):
    run(ctx, 'churn')


@case(id='scripts.documents.tabs', name='Userscript document lifecycle: tabs',
      tags=['phase2','documents','followup'], requires=['device', 'chrome', 'debug'], timeout=145,
      paths=['tools/fixtures/userscripts/*','tools/regression/execution.py'])
def test_tabs(ctx):
    run(ctx, 'tabs')
