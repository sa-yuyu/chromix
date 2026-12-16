from regression.plan import case


@case(id='adblock.legacy.web', name='On-device rule, cosmetic and scriptlet comparison', tags=['comparison'],
      requires=['device', 'chrome', 'debug'], timeout=480)
def test_adblock(ctx):
    ctx.tool('func', '--no-install', '--adblock')


@case(id='adblock.frames.restore', name='Native restoration in isolated frames', tags=['comparison', 'frames-legacy'],
      requires=['device', 'chrome', 'debug'], timeout=360)
def test_frames(ctx):
    ctx.tool('func', '--no-install', '--oopif-mode', 'restore')
