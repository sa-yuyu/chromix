from regression.filter_matrix import run
from regression.plan import case


@case(id='adblock.external.workers', name='Dedicated Worker queries from four documents',
      tags=['external','external_filter','external_workers'], requires=['device','chrome','debug'], timeout=125,
      paths=['tools/fixtures/filter-matrix.js','tools/regression/filter_matrix.py','tools/watch_oopif.mjs',
             'app/src/main/java/io/github/chromix/adblock/AdBlock*.java'])
def test_workers(ctx):
    run(ctx, scripts=False, filtering=True, frame_workers=True)


@case(id='adblock.external.disabled', name='Retain original Worker queries in all frames with filtering off',
      tags=['external','external_filter','external_workers'], requires=['device','chrome','debug'], timeout=125,
      paths=['tools/fixtures/filter-matrix.js','tools/regression/filter_matrix.py','tools/watch_oopif.mjs',
             'app/src/main/java/io/github/chromix/adblock/AdBlock*.java'])
def test_disabled(ctx):
    run(ctx, scripts=False, filtering=False, frame_workers=True)
