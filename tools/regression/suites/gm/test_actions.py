from regression.actions import run
from regression.plan import case


@case(id='gm.native.actions', name='Native menu routing and GM log integrity',
      tags=['phase2', 'native_actions'], requires=['device', 'chrome', 'debug'], timeout=120,
      paths=['tools/fixtures/userscripts/probe*', 'tools/regression/actions.py',
             'app/src/debug/java/io/github/chromix/DebugScriptProbe.java'])
def test_actions(ctx):
    run(ctx)
