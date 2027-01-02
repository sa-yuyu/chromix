from regression.filter_matrix import run
from regression.plan import case


@case(id='adblock.frames.filter', name='Isolated filtering matrix: filter',
      tags=['external','external_filter','phase3','filter_filter','dual_chrome'], requires=['device','chrome','debug'], timeout=125,
      paths=['tools/fixtures/filter-matrix.js','tools/regression/filter_matrix.py','tools/watch_oopif.mjs',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java',
             'app/src/main/java/io/github/chromix/adblock/AdBlock*.java'])
def test_filter(ctx):
    run(ctx, scripts=False, filtering=True, degraded=False)


@case(id='adblock.frames.both', name='Isolated filtering matrix: both',
      tags=['phase3','filter_both','dual_chrome'], requires=['device','chrome','debug'], timeout=125,
      paths=['tools/fixtures/filter-matrix.js','tools/regression/filter_matrix.py','tools/watch_oopif.mjs',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java',
             'app/src/main/java/io/github/chromix/adblock/AdBlock*.java'])
def test_both(ctx):
    run(ctx, scripts=True, filtering=True, degraded=False)


@case(id='adblock.frames.scripts', name='Isolated filtering matrix: scripts',
      tags=['phase3','filter_scripts','dual_chrome'], requires=['device','chrome','debug'], timeout=125,
      paths=['tools/fixtures/filter-matrix.js','tools/regression/filter_matrix.py','tools/watch_oopif.mjs',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java',
             'app/src/main/java/io/github/chromix/adblock/AdBlock*.java'])
def test_scripts(ctx):
    run(ctx, scripts=True, filtering=False, degraded=False)


@case(id='adblock.frames.neither', name='Isolated filtering matrix: neither',
      tags=['phase3','filter_neither','dual_chrome'], requires=['device','chrome','debug'], timeout=125,
      paths=['tools/fixtures/filter-matrix.js','tools/regression/filter_matrix.py','tools/watch_oopif.mjs',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java',
             'app/src/main/java/io/github/chromix/adblock/AdBlock*.java'])
def test_neither(ctx):
    run(ctx, scripts=False, filtering=False, degraded=False)


@case(id='adblock.frames.degraded', name='Isolated filtering matrix: degraded',
      tags=['phase3','filter_degraded','dual_chrome'], requires=['device','chrome','debug'], timeout=125,
      paths=['tools/fixtures/filter-matrix.js','tools/regression/filter_matrix.py','tools/watch_oopif.mjs',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java',
             'app/src/main/java/io/github/chromix/adblock/AdBlock*.java'])
def test_degraded(ctx):
    run(ctx, scripts=False, filtering=True, degraded=True)
