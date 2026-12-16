"""Read-only checks for a locally supplied release candidate. Never publish or install."""
import hashlib
from zipfile import ZipFile
import json

from regression.plan import ROOT, git
from regression.runner import Failure, Uncovered


def inspect_package(ctx):
    apk = ctx.options.apk
    if not apk or not apk.is_file():
        raise Uncovered('supply the candidate with --apk')
    with ZipFile(apk) as bundle:
        entries = bundle.namelist()
        if 'AndroidManifest.xml' not in entries or 'classes.dex' not in entries:
            raise Failure('not a module APK')
        if len(entries) != len(set(entries)) or bundle.testzip() is not None:
            raise Failure('corrupt or duplicate APK entries')
        if 'lib/arm64-v8a/libchromix_devtools.so' not in entries:
            raise Failure('missing native bridge')
        dex = [bundle.read(name) for name in entries if name.endswith('.dex')]
        if any(b'io.github.chromix.DEBUG_SCRIPT_PROBE' in d for d in dex):
            raise Failure('debug actions in candidate')
        if any(marker in blob for blob in dex for marker in (
                b'selftest_start', b'selftest_status', b'selftest_cancel',
                b'__chrome_userscripts_selftest', b'io/github/chromix/selftest/')):
            raise Failure('legacy self-test protocol still packaged')
        if not any(b'io/github/chromix/ChromixModule;' in d for d in dex):
            raise Failure('wrong module')
        scripts = [name for name in entries if 'selftest' in name.lower() and name.endswith('.js')]
        ctx.event('candidate', sha256=hashlib.sha256(apk.read_bytes()).hexdigest(),
                  selftest_scripts=len(scripts))
        if scripts:
            raise Failure('legacy self-test assets still packaged')
    inventory = json.loads((ROOT/'tools/fixtures/legacy-cases.json').read_text())
    if any(row['state'] != 'verified' for group in inventory.values() for row in group):
        raise Uncovered('legacy migration comparison incomplete')


def verify_evidence(apk, evidence):
    if not evidence or not evidence.is_file():
        raise Uncovered('a release evidence bundle is required')
    def unique(fields):
        if len(dict(fields)) != len(fields):
            raise Failure('duplicate evidence key')
        return dict(fields)
    data = json.loads(evidence.read_text(), object_pairs_hook=unique)
    if not isinstance(data, dict):
        raise Failure('invalid evidence format')
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    head = git('rev-parse', 'HEAD').strip()
    if data.get('commit') != head or data.get('apk_sha256') != digest:
        raise Failure('stale release evidence')
    if data.get('ci') != 'success' or type(data.get('ci_run')) is not int or data['ci_run'] <= 0:
        raise Uncovered('missing CI evidence')
    checks = {'startup','script_install','filter','download','cleanup'}
    rows = data.get('black_box', [])
    if not isinstance(rows,list) or len(rows) != len(checks) or {x.get('id') for x in rows if isinstance(x, dict)} != checks:
        raise Uncovered('incomplete release black-box checks')
    if any(x.get('status') != 'pass' or not isinstance(x.get('reference'), str) or not x['reference'].strip() for x in rows):
        raise Failure('release check failed or missing evidence reference')
    for row in rows:
        path = (evidence.parent / row['reference']).resolve()
        if not path.is_relative_to(evidence.parent.resolve()) or not path.is_file() or path == evidence.resolve():
            raise Uncovered('missing local black-box report')
        if not path.stat().st_size or hashlib.sha256(path.read_bytes()).hexdigest() != row.get('sha256'):
            raise Failure('black-box report digest mismatch')
    if git('status', '--porcelain').strip():
        raise Failure('release verification requires a clean checkout')
