from regression.external import check_bundle
from regression.plan import case


@case(id='scripts.all.external', name='Verify scripts external evidence on one build',
      tags=['external','phase2'], requires=[], timeout=10,
      depends=['scripts.compat.sync',
               'scripts.compat.restart',
               'scripts.compat.cross_history',
               'scripts.compat.fallback',
               'gm.boundary.timeout',
               'gm.boundary.leave',
               'gm.boundary.disable',
               'gm.boundary.csp',
               'gm.boundary.scope',
               'gm.boundary.revoke',
               'gm.boundary.profile',
               'gm.boundary.permissions'])
def test_bundle(ctx):
    check_bundle(ctx)
