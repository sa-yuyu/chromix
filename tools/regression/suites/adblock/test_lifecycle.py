from regression.filter_lifecycle import run
from regression.plan import case


@case(id='adblock.lifecycle.frames', name='Native inheritance, scriptlet counts, frame churn and release',
      paths=['tools/fixtures/filter-lifecycle.js','tools/regression/filter_lifecycle.py',
             'tools/watch_frame_cancellations.mjs','tools/watch_oopif.mjs','tools/test_filter_lifecycle_regression.py'],
      tags=['phase3','filter_lifecycle','dual_chrome'],requires=['device','chrome','debug'],timeout=140)
def test_frames(ctx):
    run(ctx,True)


@case(id='adblock.lifecycle.disabled', name='Disabled controls for frame recreation and teardown',
      paths=['tools/fixtures/filter-lifecycle.js','tools/regression/filter_lifecycle.py',
             'tools/watch_frame_cancellations.mjs','tools/watch_oopif.mjs','tools/test_filter_lifecycle_regression.py'],
      tags=['phase3','filter_lifecycle','dual_chrome'],requires=['device','chrome','debug'],timeout=140)
def test_disabled(ctx):
    run(ctx,False)
