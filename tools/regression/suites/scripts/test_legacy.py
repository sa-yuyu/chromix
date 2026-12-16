from regression.plan import case


@case(id='scripts.legacy.heavy', name='On-device comparison including heavy cases', tags=['comparison'],
      requires=['device', 'chrome', 'debug'], timeout=600)
def test_scripts(ctx):
    ctx.tool('func', '--no-install', '--scripts', '--heavy')
