from regression.plan import case
from regression.pages import run


@case(id='tabs.recovery.healthy_31', name='Return to two hidden tabs: healthy, 31 managed',
      tags=['recovery', 'managed_31'], requires=['device', 'chrome', 'debug'], timeout=240)
def test_healthy_31(ctx):
    run(ctx, 31, opener='noopener', recovery='healthy')


@case(id='tabs.recovery.script_31', name='Return to two hidden tabs: script, 31 managed',
      tags=['recovery', 'managed_31'], requires=['device', 'chrome', 'debug'], timeout=240)
def test_script_31(ctx):
    run(ctx, 31, opener='noopener', recovery='script')


@case(id='tabs.recovery.filter_31', name='Return to two hidden tabs: filter, 31 managed',
      tags=['recovery', 'managed_31'], requires=['device', 'chrome', 'debug'], timeout=240)
def test_filter_31(ctx):
    run(ctx, 31, opener='noopener', recovery='filter')


@case(id='tabs.recovery.both_31', name='Return to two hidden tabs: both, 31 managed',
      tags=['recovery', 'managed_31'], requires=['device', 'chrome', 'debug'], timeout=240)
def test_both_31(ctx):
    run(ctx, 31, opener='noopener', recovery='both')


@case(id='tabs.recovery.healthy_32', name='Return to two hidden tabs: healthy, 32 managed',
      tags=['recovery', 'managed_32'], requires=['device', 'chrome', 'debug'], timeout=240)
def test_healthy_32(ctx):
    run(ctx, 32, opener='noopener', recovery='healthy')


@case(id='tabs.recovery.script_32', name='Return to two hidden tabs: script, 32 managed',
      tags=['recovery', 'managed_32'], requires=['device', 'chrome', 'debug'], timeout=240)
def test_script_32(ctx):
    run(ctx, 32, opener='noopener', recovery='script')


@case(id='tabs.recovery.filter_32', name='Return to two hidden tabs: filter, 32 managed',
      tags=['recovery', 'managed_32'], requires=['device', 'chrome', 'debug'], timeout=240)
def test_filter_32(ctx):
    run(ctx, 32, opener='noopener', recovery='filter')


@case(id='tabs.recovery.both_32', name='Return to two hidden tabs: both, 32 managed',
      tags=['recovery', 'managed_32'], requires=['device', 'chrome', 'debug'], timeout=240)
def test_both_32(ctx):
    run(ctx, 32, opener='noopener', recovery='both')


@case(id='tabs.recovery.healthy_33', name='Return to two hidden tabs: healthy, 33 managed',
      tags=['recovery', 'managed_33'], requires=['device', 'chrome', 'debug'], timeout=240)
def test_healthy_33(ctx):
    run(ctx, 33, opener='noopener', recovery='healthy')


@case(id='tabs.recovery.script_33', name='Return to two hidden tabs: script, 33 managed',
      tags=['recovery', 'managed_33'], requires=['device', 'chrome', 'debug'], timeout=240)
def test_script_33(ctx):
    run(ctx, 33, opener='noopener', recovery='script')


@case(id='tabs.recovery.filter_33', name='Return to two hidden tabs: filter, 33 managed',
      tags=['recovery', 'managed_33'], requires=['device', 'chrome', 'debug'], timeout=240)
def test_filter_33(ctx):
    run(ctx, 33, opener='noopener', recovery='filter')


@case(id='tabs.recovery.both_33', name='Return to two hidden tabs: both, 33 managed',
      tags=['recovery', 'managed_33'], requires=['device', 'chrome', 'debug'], timeout=240)
def test_both_33(ctx):
    run(ctx, 33, opener='noopener', recovery='both')


@case(id='tabs.return.discard', name='Natural discard, reload and independent document checks',
      tags=['discard'], requires=['device', 'chrome', 'debug'], timeout=240)
def test_discard(ctx):
    run(ctx, 33, opener='noopener', recovery='discard')
