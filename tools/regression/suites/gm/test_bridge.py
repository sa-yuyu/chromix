from regression.plan import case
import sys


@case(id='gm.bridge.roundtrip', name='GM API and response integrity', tags=['smoke'],
      requires=['device','chrome','debug'], paths=['tools/test_gm_bridge.py'], timeout=240)
def test_bridge(ctx):
    ctx.command(sys.executable, '-B', 'tools/test_gm_bridge.py')


@case(id='gm.network.connection', name='GM network lifecycle', tags=['network'],
      requires=['device','chrome','debug'], paths=['tools/test_gm_connection.py'], timeout=240)
def test_connection(ctx):
    ctx.command(sys.executable, '-B', 'tools/test_gm_connection.py')
