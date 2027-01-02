from regression.compatibility import run
from regression.plan import case


@case(id='scripts.compat.sync', name='Bidirectional value changes across two live tabs',
      tags=['external', 'external_scripts', 'phase2', 'compatibility', 'compat_sync', 'dual_chrome'], requires=['device', 'chrome', 'debug'], timeout=105,
      paths=['tools/regression/compatibility.py', 'tools/fixtures/userscripts/sync.user.js'])
def test_sync(ctx):
    run(ctx, 'sync')


@case(id='scripts.compat.values_start', name='Confirmed writes before immediate document-start navigation',
      tags=['phase2', 'compatibility', 'values_navigation', 'dual_chrome'], requires=['device', 'chrome', 'debug'], timeout=90,
      paths=['tools/regression/compatibility.py', 'tools/fixtures/userscripts/value_navigation.user.js'])
def test_values_start(ctx):
    run(ctx, 'value_navigation', 'document-start')


@case(id='scripts.compat.values_page', name='Page-world document-start reads committed edits before site scripts',
      tags=['phase2', 'compatibility', 'values_navigation', 'dual_chrome'], requires=['device', 'chrome', 'debug'], timeout=90,
      paths=['tools/regression/compatibility.py', 'tools/fixtures/userscripts/value_navigation.user.js'])
def test_values_page(ctx):
    run(ctx, 'value_navigation', 'document-start', realm='page')


@case(id='scripts.compat.values_end', name='Confirmed writes before immediate document-end navigation',
      tags=['phase2', 'compatibility', 'values_navigation', 'dual_chrome'], requires=['device', 'chrome', 'debug'], timeout=90,
      paths=['tools/regression/compatibility.py', 'tools/fixtures/userscripts/value_navigation.user.js'])
def test_values_end(ctx):
    run(ctx, 'value_navigation', 'document-end')


@case(id='scripts.compat.values_independent', name='GM writes survive another script failing to load a dependency',
      tags=['phase2', 'compatibility', 'values_navigation', 'dual_chrome'], requires=['device', 'chrome', 'debug'], timeout=90,
      paths=['tools/regression/compatibility.py', 'tools/fixtures/userscripts/value_navigation.user.js'])
def test_values_independent(ctx):
    run(ctx, 'value_navigation', 'document-start', broken_dependency=True)


@case(id='scripts.compat.restart', name='Script and value persistence after browser process restart',
      tags=['external', 'external_scripts', 'phase2', 'compatibility', 'compat_restart', 'dual_chrome'], requires=['device', 'chrome', 'debug'], timeout=105,
      paths=['tools/regression/compatibility.py', 'tools/fixtures/userscripts/restart.user.js'])
def test_restart(ctx):
    run(ctx, 'restart')


@case(id='scripts.compat.cross_history', name='Cross-site back and forward BFCache restoration',
      tags=['external', 'external_scripts', 'phase2', 'compatibility', 'compat_cross_history', 'dual_chrome'], requires=['device', 'chrome', 'debug'], timeout=105,
      paths=['tools/regression/compatibility.py', 'tools/fixtures/userscripts/cross_history.user.js'])
def test_cross_history(ctx):
    run(ctx, 'cross_history')


@case(id='scripts.compat.fallback', name='Auto page control and opener content fallback',
      tags=['external', 'external_scripts', 'phase2', 'compatibility', 'compat_fallback', 'dual_chrome'], requires=['device', 'chrome', 'debug'], timeout=105,
      paths=['tools/regression/compatibility.py', 'tools/fixtures/userscripts/fallback.user.js'])
def test_fallback(ctx):
    run(ctx, 'fallback')
