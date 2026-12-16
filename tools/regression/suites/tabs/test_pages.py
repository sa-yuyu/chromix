from regression.plan import case
from regression.pages import run


@case(id='tabs.pages.both', name='Three-level navigation: both', tags=['matrix'],
      requires=['device', 'chrome', 'debug'], timeout=180)
def test_both(ctx):
    run(ctx, 4, opener='noopener')


@case(id='tabs.pages.filter', name='Three-level navigation: filter', tags=['matrix'],
      requires=['device', 'chrome', 'debug'], timeout=180)
def test_filter(ctx):
    run(ctx, 4, scripts=False, opener='noopener')


@case(id='tabs.pages.scripts', name='Three-level navigation: scripts', tags=['matrix'],
      requires=['device', 'chrome', 'debug'], timeout=180)
def test_scripts(ctx):
    run(ctx, 4, filtering=False, opener='noopener')


@case(id='tabs.pages.neither', name='Three-level navigation: neither', tags=['matrix'],
      requires=['device', 'chrome', 'debug'], timeout=180)
def test_neither(ctx):
    run(ctx, 4, scripts=False, filtering=False, opener='noopener')


@case(id='tabs.pages.isolated', name='Three-level navigation: isolated', tags=['frames'],
      requires=['device', 'chrome', 'debug'], timeout=180)
def test_isolated(ctx):
    run(ctx, 8, isolated=True, opener='noopener')


@case(id='tabs.pages.switch', name='Three-level navigation: switch', tags=['smoke'],
      requires=['device', 'chrome', 'debug'], timeout=180)
def test_switch(ctx):
    run(ctx, 4, switch=True, opener='noopener')


@case(id='tabs.pages.pressure', name='Three-level navigation: pressure', tags=['stress'],
      requires=['device', 'chrome', 'debug'], timeout=720)
def test_pressure(ctx):
    run(ctx, 106, isolated=True, stress=True)


@case(id='tabs.pages.boundary', name='Three-level navigation: boundary', tags=['boundary'],
      requires=['device', 'chrome', 'debug'], timeout=720)
def test_boundary(ctx):
    run(ctx, 106, isolated=True)


@case(id='tabs.pages.missing', name='Three-level navigation: missing', tags=['fault'],
      requires=['device', 'chrome', 'debug'], timeout=180)
def test_missing(ctx):
    run(ctx, 4, fault="missing")


@case(id='tabs.pages.interrupt', name='Three-level navigation: interrupt', tags=['fault'],
      requires=['device', 'chrome', 'debug'], timeout=180)
def test_interrupt(ctx):
    run(ctx, 4, fault="interrupt")


@case(id='tabs.newwindow.opener', name='New tabs retaining opener', tags=['window', 'opener'],
      requires=['device', 'chrome', 'debug'], timeout=180)
def test_opener(ctx):
    run(ctx, 4, opener='opener')


@case(id='tabs.newwindow.mixed', name='Alternating noopener and opener from page three',
      tags=['opener'], requires=['device', 'chrome', 'debug'], timeout=180)
def test_mixed(ctx):
    run(ctx, 4, opener='mixed')


@case(id='tabs.newwindow.noopener', name='New tabs without opener', tags=['window'],
      requires=['device', 'chrome', 'debug'], timeout=180)
def test_noopener(ctx):
    run(ctx, 4, opener='noopener')


@case(id='tabs.pages.preflight', name='One page and two isolated subframes', tags=['smoke'],
      requires=['device', 'chrome', 'debug'], timeout=90)
def test_preflight(ctx):
    run(ctx, 1, isolated=True, opener='noopener')


@case(id='tabs.return.original', name='Switch back with the same document, without opener',
      tags=['return'], requires=['device', 'chrome', 'debug'], timeout=150)
def test_original(ctx):
    run(ctx, 4, switch=True, opener='noopener')


@case(id='tabs.pages.pressure_noopener', name='Limited processes, 106 pages without opener',
      tags=['stress-control'], requires=['device', 'chrome', 'debug'], timeout=720)
def test_pressure_control(ctx):
    run(ctx, 106, isolated=True, stress=True, opener='noopener')
