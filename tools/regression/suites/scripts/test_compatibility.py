from regression.compatibility import run
from regression.plan import case


@case(id='scripts.compat.sync', name='Bidirectional value changes across two live tabs',
      tags=['external', 'external_scripts', 'phase2', 'compatibility', 'compat_sync'], requires=['device', 'chrome', 'debug'], timeout=105,
      paths=['tools/regression/compatibility.py', 'tools/fixtures/userscripts/sync.user.js'])
def test_sync(ctx):
    run(ctx, 'sync')


@case(id='scripts.compat.restart', name='Script and value persistence after browser process restart',
      tags=['external', 'external_scripts', 'phase2', 'compatibility', 'compat_restart'], requires=['device', 'chrome', 'debug'], timeout=105,
      paths=['tools/regression/compatibility.py', 'tools/fixtures/userscripts/restart.user.js'])
def test_restart(ctx):
    run(ctx, 'restart')


@case(id='scripts.compat.cross_history', name='Cross-site back and forward BFCache restoration',
      tags=['external', 'external_scripts', 'phase2', 'compatibility', 'compat_cross_history'], requires=['device', 'chrome', 'debug'], timeout=105,
      paths=['tools/regression/compatibility.py', 'tools/fixtures/userscripts/cross_history.user.js'])
def test_cross_history(ctx):
    run(ctx, 'cross_history')


@case(id='scripts.compat.fallback', name='Auto page control and opener content fallback',
      tags=['external', 'external_scripts', 'phase2', 'compatibility', 'compat_fallback'], requires=['device', 'chrome', 'debug'], timeout=105,
      paths=['tools/regression/compatibility.py', 'tools/fixtures/userscripts/fallback.user.js'])
def test_fallback(ctx):
    run(ctx, 'fallback')
