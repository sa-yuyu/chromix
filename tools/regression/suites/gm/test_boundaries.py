from regression.boundaries import run
from regression.plan import case


@case(id='gm.boundary.timeout', name='GM download timeout and callback sequence', tags=['external', 'external_scripts', 'phase2', 'boundaries', 'boundary_timeout'],
      requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/regression/boundaries.py', 'tools/fixtures/userscripts/boundary-*.user.js'])
def test_timeout(ctx):
    run(ctx, 'timeout')


@case(id='gm.boundary.leave', name='Close the originating tab during GM download', tags=['external', 'external_scripts', 'phase2', 'boundaries', 'boundary_leave'],
      requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/regression/boundaries.py', 'tools/fixtures/userscripts/boundary-*.user.js'])
def test_leave(ctx):
    run(ctx, 'leave')


@case(id='gm.boundary.disable', name='Disable scripts during GM download', tags=['external', 'external_scripts', 'phase2', 'boundaries', 'boundary_disable'],
      requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/regression/boundaries.py', 'tools/fixtures/userscripts/boundary-*.user.js'])
def test_disable(ctx):
    run(ctx, 'disable')


@case(id='gm.boundary.csp', name='Strict CSP element insertion and same-origin controls', tags=['external', 'external_scripts', 'phase2', 'boundaries', 'boundary_csp'],
      requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/regression/boundaries.py', 'tools/fixtures/userscripts/boundary-*.user.js'])
def test_csp(ctx):
    run(ctx, 'csp')


@case(id='gm.boundary.scope', name='Synthetic cookie scope denial for list, set and delete', tags=['external', 'external_scripts', 'phase2', 'boundaries', 'boundary_scope'],
      requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/regression/boundaries.py', 'tools/fixtures/userscripts/boundary-*.user.js'])
def test_scope(ctx):
    run(ctx, 'scope')
