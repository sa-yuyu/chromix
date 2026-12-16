from regression.plan import case
from regression.pages import run


@case(id='scripts.page.early', name='Initial document and GM round trip without filtering',
      tags=['single'], requires=['device', 'chrome', 'debug'], timeout=90)
def test_early(ctx):
    run(ctx, 1, filtering=False)


@case(id='scripts.page.combined', name='Initial document and GM with filtering',
      tags=['single'], requires=['device', 'chrome', 'debug'], timeout=90)
def test_combined(ctx):
    run(ctx, 1)
