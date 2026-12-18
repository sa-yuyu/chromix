from regression.plan import case
from regression.execution import run


@case(id='gm.values.storage', name='Legacy and modern values, listeners, dependencies and grant isolation',
      tags=['values', 'phase2'], requires=['device', 'chrome', 'debug'], timeout=120,
      paths=['tools/fixtures/userscripts/*', 'tools/regression/execution.py'])
def test_storage(ctx):
    run(ctx, 'storage')


@case(id='gm.values.capacity', name='Userscript capacity including large transfers',
      tags=['values', 'phase2', 'capacity'], requires=['device', 'chrome', 'debug'], timeout=240,
      paths=['tools/fixtures/userscripts/*', 'tools/regression/execution.py'])
def test_capacity(ctx):
    run(ctx, 'capacity')


@case(id='gm.values.network', name='Userscript network including large transfers',
      tags=['values', 'phase2', 'network'], requires=['device', 'chrome', 'debug'], timeout=240,
      paths=['tools/fixtures/userscripts/*', 'tools/regression/execution.py'])
def test_network(ctx):
    run(ctx, 'network')
