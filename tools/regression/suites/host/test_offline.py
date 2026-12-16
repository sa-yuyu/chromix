from regression.plan import ROOT, case
import sys


@case(id='host.docs.links', name='Check local Markdown links', tags=['docs'], requires=[], timeout=20)
def test_links(ctx):
    import re
    for name in ('README.md', 'README.en.md'):
        for link in re.findall(r'\]\(([^() ]+)\)', (ROOT/name).read_text()):
            if ':' not in link and not link.startswith(('#', '/')):
                assert (ROOT/link.split('#')[0]).exists()


@case(id='host.runner.safety', name='Runner safeguards', tags=['offline'], requires=[], timeout=120)
def test_python(ctx):
    ctx.command(sys.executable, '-B', '-m', 'unittest', 'discover', '-s', 'tools', '-p', 'test_*_*.py')


@case(id='host.build.fast', name='JVM, JS, Rust and native', tags=['offline'], requires=[], timeout=1200)
def test_build(ctx):
    ctx.tool('fast')
