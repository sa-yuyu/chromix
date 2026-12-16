from regression.plan import case
from regression.execution import run


@case(id='gm.local.cookies', name='Synthetic local cookie values, legacy callbacks and scope',
      tags=['phase2', 'local_values'], requires=['device', 'chrome', 'debug'], timeout=130,
      paths=['tools/fixtures/userscripts/*', 'tools/regression/execution.py'])
def test_local(ctx):
    run(ctx, 'cookies')
