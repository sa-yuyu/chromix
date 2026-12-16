from regression.plan import case
from regression.system_actions import run


@case(id='gm.system.actions', name='Clipboard, notification lifecycle, click and reload cleanup',
      tags=['phase2', 'gm_system'], requires=['device', 'chrome', 'debug'], timeout=120,
      paths=['tools/fixtures/userscripts/system.user.js', 'tools/regression/system_actions.py',
             'tools/regression/actions.py', 'app/src/debug/java/io/github/chromix/Debug*Probe.java'])
def test_system(ctx):
    run(ctx)
