from regression.plan import case
from regression.execution import run


@case(id='gm.files.downloads', name='GM download data, Blob, HTTP, cancellation and 33 MiB integrity',
      tags=['phase2', 'gm_files'], requires=['device', 'chrome', 'debug'], timeout=240,
      paths=['tools/fixtures/userscripts/*','tools/regression/execution.py','tools/regression/download_files.py'])
def test_downloads(ctx):
    run(ctx, 'downloads')


@case(id='gm.files.large', name='HTTP and Blob downloads over 256 MiB',
      tags=['boundary', 'large_download'], requires=['device', 'chrome', 'debug'], timeout=300,
      paths=['tools/fixtures/userscripts/downloads.user.js','tools/regression/download_files.py',
             'tools/regression/execution.py'])
def test_large_downloads(ctx):
    run(ctx, 'downloads', large_downloads=True)
