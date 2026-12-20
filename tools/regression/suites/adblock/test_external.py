from regression.filter_external import run as probe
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


@case(id='adblock.external.history', name='Filter on cross-site BFCache return',
      tags=['external','external_filter','external_new_filter','check_history'],
      requires=['device','chrome','debug'], timeout=145,
      paths=['tools/regression/filter_external.py','tools/fixtures/filter-external.js',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java'])
def test_history(ctx):
    probe(ctx,'history',enabled=True)


@case(id='adblock.external.restart', name='Rebuild debug rules after browser restart',
      tags=['external','external_filter','external_new_filter','check_restart'],
      requires=['device','chrome','debug'], timeout=145,
      paths=['tools/regression/filter_external.py','tools/fixtures/filter-external.js',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java'])
def test_restart(ctx):
    probe(ctx,'restart',enabled=True)


@case(id='adblock.external.popup_off', name='Preserve popup requests with filtering disabled',
      tags=['external','external_filter','external_new_filter','check_popup','check_repair'],
      requires=['device','chrome','debug'], timeout=145,
      paths=['tools/regression/filter_external.py','tools/fixtures/filter-external.js',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java'])
def test_popup_off(ctx):
    probe(ctx,'popup',enabled=False)


@case(id='adblock.external.popup', name='Filter requests in a user-opened popup',
      tags=['external','external_filter','external_new_filter','check_popup','check_repair'],
      requires=['device','chrome','debug'], timeout=145,
      paths=['tools/regression/filter_external.py','tools/fixtures/filter-external.js',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java'])
def test_popup(ctx):
    probe(ctx,'popup',enabled=True)


@case(id='adblock.external.scriptlets_off', name='JSON pruning and property read abortion with filtering disabled',
      tags=['external','external_filter','external_new_filter','check_scriptlets'],
      requires=['device','chrome','debug'], timeout=145,
      paths=['tools/regression/filter_external.py','tools/fixtures/filter-external.js',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java'])
def test_scriptlets_off(ctx):
    probe(ctx,'scriptlets',enabled=False)


@case(id='adblock.external.scriptlets', name='JSON pruning and property read abortion',
      tags=['external','external_filter','external_new_filter','check_scriptlets'],
      requires=['device','chrome','debug'], timeout=145,
      paths=['tools/regression/filter_external.py','tools/fixtures/filter-external.js',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java'])
def test_scriptlets(ctx):
    probe(ctx,'scriptlets',enabled=True)


@case(id='adblock.external.service_off', name='Service Worker query filtering with filtering disabled',
      tags=['external','external_filter','external_new_filter','check_service'],
      requires=['device','chrome','debug'], timeout=145,
      paths=['tools/regression/filter_external.py','tools/fixtures/filter-external.js',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java'])
def test_service_off(ctx):
    probe(ctx,'service',enabled=False)


@case(id='adblock.external.service', name='Service Worker query filtering',
      tags=['external','external_filter','external_new_filter','check_service'],
      requires=['device','chrome','debug'], timeout=145,
      paths=['tools/regression/filter_external.py','tools/fixtures/filter-external.js',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java'])
def test_service(ctx):
    probe(ctx,'service',enabled=True)


@case(id='adblock.external.shared_off', name='Shared Worker query filtering with filtering disabled',
      tags=['external','external_filter','external_new_filter','check_shared','check_repair'],
      requires=['device','chrome','debug'], timeout=145,
      paths=['tools/regression/filter_external.py','tools/fixtures/filter-external.js',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java'])
def test_shared_off(ctx):
    probe(ctx,'shared',enabled=False)


@case(id='adblock.external.shared', name='Shared Worker query filtering',
      tags=['external','external_filter','external_new_filter','check_shared','check_repair'],
      requires=['device','chrome','debug'], timeout=145,
      paths=['tools/regression/filter_external.py','tools/fixtures/filter-external.js',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java'])
def test_shared(ctx):
    probe(ctx,'shared',enabled=True)


@case(id='adblock.external.shared_new', name='Filter a new Shared Worker after browser reconnect',
      tags=['external','external_filter','check_shared'], requires=['device','chrome','debug'], timeout=145,
      paths=['tools/regression/filter_external.py','tools/fixtures/filter-external.js',
             'app/src/debug/java/io/github/chromix/adblock/DebugFrames.java',
             'app/src/main/java/io/github/chromix/adblock/AdBlockBrowser.java',
             'app/src/main/java/io/github/chromix/adblock/AdBlockFrameFetch.java'])
def test_shared_new(ctx):
    probe(ctx,'renew')


@case(id='adblock.external.shared_recovery', name='Filter surviving and new Shared Workers after browser reconnect',
      tags=['external','external_filter','check_shared','fault'], requires=['device','chrome','debug'], timeout=145,
      paths=['tools/regression/filter_external.py','tools/fixtures/filter-external.js',
             'app/src/debug/java/io/github/chromix/adblock/DebugFrames.java',
             'app/src/main/java/io/github/chromix/adblock/AdBlockBrowser.java',
             'app/src/main/java/io/github/chromix/adblock/AdBlockFrameFetch.java'])
def test_shared_recovery(ctx):
    probe(ctx,'reconnect')


@case(id='adblock.external.public', name='Public HTTPS requests with two controls',
      tags=['external','external_filter','external_new_filter','check_public', 'boundary'],
      requires=['device','chrome','debug'], timeout=145,
      paths=['tools/regression/filter_external.py','tools/fixtures/filter-external.js',
             'app/src/debug/java/io/github/chromix/adblock/DebugFilterRules.java'])
def test_public(ctx):
    probe(ctx,'public',enabled=True)


@case(id='adblock.external.live', name='Refresh and compile the built-in EasyList in an isolated database',
      tags=['external','external_filter','external_new_filter','boundary','check_live'],
      requires=['device','chrome','debug'], timeout=110,
      paths=['tools/regression/filter_external.py','app/src/debug/java/io/github/chromix/adblock/DebugSubscription.java'])
def test_live(ctx):
    from regression.filter_external import live
    live(ctx)
