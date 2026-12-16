from regression.plan import case
from regression.execution import run


@case(id='gm.files.downloads', name='GM download data, Blob, HTTP, cancellation and 33 MiB integrity',
      tags=['phase2', 'gm_files'], requires=['device', 'chrome', 'debug'], timeout=240,
      paths=['tools/fixtures/userscripts/*','tools/regression/execution.py','tools/regression/download_files.py'])
def test_downloads(ctx):
    run(ctx, 'downloads')
