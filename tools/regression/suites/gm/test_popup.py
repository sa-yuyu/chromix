from regression.plan import case
from regression.popup import run


@case(id='gm.popup.continuity', name='GM storage, tab and requests across popup navigation',
      tags=['popup', 'popup_gm', 'opener'], requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/fixtures/popup*', 'tools/regression/popup.py'])
def test_continuity(ctx):
    run(ctx, True, gm=True)
