from regression.external import check_bundle
from regression.plan import case


@case(id='adblock.all.external', name='Verify adblock external evidence on one build',
      tags=['external','phase3','boundary'], requires=[], timeout=10,
      depends=['adblock.external.workers',
               'adblock.external.disabled',
               'adblock.frames.filter',
               'adblock.subscriptions.lifecycle',
               'adblock.external.history',
               'adblock.external.restart',
               'adblock.external.popup_off',
               'adblock.external.popup',
               'adblock.external.scriptlets_off',
               'adblock.external.scriptlets',
               'adblock.external.service_off',
               'adblock.external.service',
               'adblock.external.shared_off',
               'adblock.external.shared',
               'adblock.external.shared_new',
               'adblock.external.shared_recovery',
               'adblock.external.public',
               'adblock.external.live'])
def test_bundle(ctx):
    check_bundle(ctx)
