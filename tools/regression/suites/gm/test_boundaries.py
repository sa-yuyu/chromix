from regression.boundaries import run
from regression.plan import case


@case(id='gm.boundary.timeout', name='GM download timeout and callback sequence', tags=['external', 'external_scripts', 'phase2', 'boundaries', 'boundary_timeout'],
      requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/regression/boundaries.py', 'tools/fixtures/userscripts/boundary-*.user.js'])
def test_timeout(ctx):
    run(ctx, 'timeout')


@case(id='gm.boundary.leave', name='Close the originating tab during GM download', tags=['external', 'external_scripts', 'phase2', 'boundaries', 'boundary_leave'],
      requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/regression/boundaries.py', 'tools/fixtures/userscripts/boundary-*.user.js'])
def test_leave(ctx):
    run(ctx, 'leave')


@case(id='gm.boundary.disable', name='Disable scripts during GM download', tags=['external', 'external_scripts', 'phase2', 'boundaries', 'boundary_disable'],
      requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/regression/boundaries.py', 'tools/fixtures/userscripts/boundary-*.user.js'])
def test_disable(ctx):
    run(ctx, 'disable')


@case(id='gm.boundary.csp', name='Strict CSP element insertion and same-origin controls', tags=['external', 'external_scripts', 'phase2', 'boundaries', 'boundary_csp'],
      requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/regression/boundaries.py', 'tools/fixtures/userscripts/boundary-*.user.js'])
def test_csp(ctx):
    run(ctx, 'csp')


@case(id='gm.boundary.scope', name='Synthetic cookie scope denial for list, set and delete', tags=['external', 'external_scripts', 'phase2', 'boundaries', 'boundary_scope'],
      requires=['device', 'chrome', 'debug'], timeout=100,
      paths=['tools/regression/boundaries.py', 'tools/fixtures/userscripts/boundary-*.user.js'])
def test_scope(ctx):
    run(ctx, 'scope')


@case(id='gm.boundary.revoke', name='Disable one script while its peer completes a download',
      tags=['external','external_scripts','phase2','boundaries','external_new_scripts'],
      requires=['device','chrome','debug'], timeout=105,
      paths=['tools/regression/boundaries.py','tools/fixtures/userscripts/boundary-*.user.js',
             'app/src/androidTest/java/io/github/chromix/script/ScriptCookieCdpDeviceTest.java'])
def test_revoke(ctx):
    run(ctx, 'revoke')


@case(id='gm.boundary.profile', name='Reject non-current store selection for script operations',
      tags=['external','external_scripts','phase2','boundaries','external_new_scripts'],
      requires=['device','chrome','debug'], timeout=105,
      paths=['tools/regression/boundaries.py','tools/fixtures/userscripts/boundary-*.user.js',
             'app/src/androidTest/java/io/github/chromix/script/ScriptCookieCdpDeviceTest.java'])
def test_profile(ctx):
    run(ctx, 'profile')
    instrument('testIncognitoRejectedBeforeResolvingTab')
    ctx.event('private_tab_guard',operations=3)


@case(id='gm.boundary.permissions', name='Check per-script and global permissions on synthetic rows',
      tags=['external','external_scripts','phase2','boundaries','external_new_scripts'],
      requires=['device','chrome','debug'], timeout=105,
      paths=['tools/regression/boundaries.py','tools/fixtures/userscripts/boundary-*.user.js',
             'app/src/androidTest/java/io/github/chromix/script/ScriptCookieCdpDeviceTest.java'])
def test_permissions(ctx):
    instrument('testPermissionMatrixForIndependentScripts')
    ctx.event('permission_matrix', combinations=4, scripts=2)


def instrument(method):
    import re
    from regression.runner import Failure
    from test_cold_start import adb, ensure_test_apk
    ensure_test_apk()
    selector = 'io.github.chromix.script.ScriptCookieCdpDeviceTest#'+method
    result = adb('shell','am','instrument','-w','-e','class',selector,
                 'io.github.sa_yuyu.chromix.test/android.test.InstrumentationTestRunner')
    if not re.search(r'OK \(1 tests?\)',result) or 'FAILURES' in result:
        raise Failure(method+' failed or did not run')
