from regression.plan import case


@case(id='browser.navigation.cold', name='Cold start without reload', tags=['smoke'],
      requires=['device', 'chrome', 'debug'], timeout=300)
def test_cold(ctx):
    ctx.tool('func', '--no-install', '--cold')


@case(id='browser.navigation.warm', name='Warm navigation with and without @noframes', tags=['smoke'],
      requires=['device', 'chrome', 'debug'], timeout=300)
def test_warm(ctx):
    from regression.runner import Failure
    from test_warm_navigation import run
    if not run(1, ctx.folder):
        raise Failure('warm navigation failed, see warm-frames.json and warm-noframes.json')


@case(id='browser.settings.roundtrip', name='Settings round trip and hook status', tags=['settings'],
      requires=['device', 'chrome', 'debug'], timeout=480)
def test_settings(ctx):
    ctx.tool('func', '--no-install', '--settings', '--hooks')


@case(id='browser.download.direct', name='Direct, redirected and cancelled downloads', tags=['download'],
      paths=['tools/test_download_once.py', 'app/src/androidTest/java/io/github/chromix/ui/DownloadDriver.java'],
      requires=['device', 'chrome', 'debug'], timeout=360)
def test_download(ctx):
    import sys
    ctx.command(sys.executable, '-B', 'tools/test_download_once.py', '--auto')
