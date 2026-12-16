from regression.filter_lifecycle import run
from regression.plan import case


@case(id='adblock.lifecycle.frames', name='Native inheritance, scriptlet counts, frame churn and release',
      tags=['phase3','filter_lifecycle'],requires=['device','chrome','debug'],timeout=140)
def test_frames(ctx):
    run(ctx,True)


@case(id='adblock.lifecycle.disabled', name='Disabled controls for frame recreation and teardown',
      tags=['phase3','filter_lifecycle'],requires=['device','chrome','debug'],timeout=140)
def test_disabled(ctx):
    run(ctx,False)
