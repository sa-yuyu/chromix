from regression.plan import case
from regression.popup import run


@case(id='scripts.popup.opener', name='Same-origin popup recovery and next navigation',
      tags=['popup', 'window', 'opener'], requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/fixtures/popup*', 'tools/regression/popup.py'])
def test_opener(ctx):
    run(ctx, True)


@case(id='scripts.popup.noopener', name='Noopener late scripts stay in page world',
      tags=['popup', 'window'], requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/fixtures/popup*', 'tools/regression/popup.py'])
def test_noopener(ctx):
    run(ctx, False)


@case(id='scripts.popup.slow', name='Slow popup keeps its root connection through DOMContentLoaded',
      tags=['popup', 'window', 'opener'], requires=['device', 'chrome', 'debug'], timeout=110,
      paths=['tools/fixtures/popup*', 'tools/regression/popup.py'])
def test_slow(ctx):
    run(ctx, True, slow=True)
