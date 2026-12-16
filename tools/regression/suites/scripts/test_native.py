import re
import runpy

from regression.plan import case, ROOT
from regression.runner import Failure


@case(id='scripts.native.store', name='Independent script stores, matching, backup and invalid restore',
      tags=['phase2', 'native_scripts'], requires=['device','chrome','debug'], timeout=100)
def test_store(ctx):
    from test_cold_start import adb, ensure_test_apk
    ensure_test_apk()
    selector = 'io.github.chromix.script.ScriptStoreIsolationDeviceTest#testIndependentStoresAndNativeDiagnostics'
    result = adb('shell','am','instrument','-w','-e','class',selector,
                 'io.github.sa_yuyu.chromix.test/android.test.InstrumentationTestRunner')
    if not re.search(r'OK \(1 tests?\)', result) or 'FAILURES' in result:
        raise Failure('Android store checks failed or did not run')
    for key in ('matching','backup'):
        ctx.event('execution',legacy=key,count=1,ok=True)


@case(id='scripts.native.bridge', name='Browser native bridge status',
      tags=['phase2','native_scripts'], requires=['device','chrome','debug'], timeout=90)
def test_bridge(ctx):
    tools = runpy.run_path(str(ROOT/'tools/test'))
    tools['ensure_chrome_debug_receiver'](ctx.adb)
    status = tools['wait_hooks_ready'](ctx.adb).get('nativeBridge', {})
    health = status.get('health')
    if health not in ('OK','DEGRADED'):
        raise Failure('missing or invalid native bridge health')
    ctx.event('execution',legacy='native_bridge',count=1,ok=True,health=health)
