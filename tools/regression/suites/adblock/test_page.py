from regression.plan import case
from regression.pages import run


@case(id='adblock.page.only', name='Filtering without any userscript bridge',
      tags=['single'], requires=['device', 'chrome', 'debug'], timeout=90)
def test_only(ctx):
    run(ctx, 1, scripts=False)


@case(id='adblock.page.control', name='Control page with both features disabled',
      tags=['single'], requires=['device', 'chrome', 'debug'], timeout=90)
def test_control(ctx):
    run(ctx, 1, scripts=False, filtering=False)
