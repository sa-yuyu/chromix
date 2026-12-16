from regression.picker import run
from regression.plan import case


@case(id='gm.files.picker', name='Android create document: save and cancel',
      tags=['phase2', 'gm_picker'], requires=['device', 'chrome', 'debug'], timeout=125,
      paths=['tools/fixtures/userscripts/picker.user.js', 'tools/regression/picker.py'])
def test_picker(ctx):
    run(ctx)
