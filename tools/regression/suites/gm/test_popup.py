from regression.plan import case
from regression.popup import run


@case(id='gm.popup.continuity', name='GM storage, batch reads and requests across popup navigation',
      tags=['popup', 'popup_gm', 'opener'], requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/fixtures/popup*', 'tools/regression/popup.py'])
def test_continuity(ctx):
    run(ctx, True, gm=True)


@case(id='gm.popup.cross_origin', name='Cross-origin opener isolates page globals and retains GM continuity',
      tags=['popup', 'popup_gm', 'opener'], requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/fixtures/popup*', 'tools/regression/popup.py'])
def test_cross_origin(ctx):
    run(ctx, True, gm=True, cross=True)


@case(id='gm.popup.noopener', name='Noopener control: page globals and GM across both documents',
      tags=['popup', 'popup_gm'], requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/fixtures/popup*', 'tools/regression/popup.py'])
def test_noopener(ctx):
    run(ctx, False, gm=True)


@case(id='gm.popup.detached', name='Opener cleared by the first document keeps privileged scripts isolated',
      tags=['popup', 'popup_gm', 'opener'], requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/fixtures/popup*', 'tools/regression/popup.py'])
def test_detached(ctx):
    run(ctx, True, gm=True, sever=True)
