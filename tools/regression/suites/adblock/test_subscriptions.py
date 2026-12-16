from regression.plan import case
from regression.subscriptions import run


@case(id='adblock.subscriptions.lifecycle', name='HTTP updates, rejected updates, offline DB and tab records',
      tags=['external','external_filter','subscriptions','phase3'], requires=['device','chrome','debug'],timeout=160,
      paths=['tools/regression/subscriptions.py','app/src/debug/java/io/github/chromix/adblock/DebugSubscription.java'])
def test_subscription(ctx):
    run(ctx)
