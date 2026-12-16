from regression.plan import case
from regression.release import inspect_package


@case(id='host.release.package', name='Release package and migration gate',
      tags=['release-only'], requires=[], timeout=60)
def test_package(ctx):
    inspect_package(ctx)


@case(id='host.release.evidence', name='Validate supplied CI and phone evidence',
      tags=['release-only'], requires=[], depends=['host.release.package'], timeout=20)
def test_release_evidence(ctx):
    from regression.release import verify_evidence
    verify_evidence(ctx.options.apk, ctx.options.evidence)
