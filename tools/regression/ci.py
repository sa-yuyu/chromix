"""Publish aggregate CI results without copying test output or device data."""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import unittest
from xml.etree import ElementTree

from regression.plan import ROOT, discover, select


def run_python_tests():
    suite = unittest.defaultTestLoader.discover(str(ROOT / 'tools'), pattern='test_*_*.py')
    result = unittest.TextTestRunner().run(suite)
    # A single test may report multiple failing subtests.
    failures = {getattr(test, 'test_case', test) for test, _ in result.failures + result.errors}
    failures.update(result.unexpectedSuccesses)
    skipped = {getattr(test, 'test_case', test) for test, _ in result.skipped} - failures
    skipped.update(result.expectedFailures)
    counts = [max(0, result.testsRun - len(failures) - len(skipped)), len(failures), len(skipped)]
    if os.getenv('GITHUB_OUTPUT'):
        with Path(os.environ['GITHUB_OUTPUT']).open('a') as out:
            print('counts=' + json.dumps(counts), file=out)
    return 0 if counts[0] and result.wasSuccessful() else 1


def junit_counts(files):
    total = failed = skipped = 0
    for file in files:
        suite = ElementTree.parse(file).getroot()
        tests = int(suite.attrib['tests'])
        errors = int(suite.get('errors', 0)) + int(suite.get('failures', 0))
        skips = int(suite.get('skipped', 0))
        if errors < 0 or skips < 0 or errors + skips > tests:
            raise ValueError('inconsistent JUnit counts')
        total += tests
        failed += errors
        skipped += skips
    return total - failed - skipped, failed, skipped


def plan_summary():
    catalog = discover()
    from regression.recovery_report import EXPECTED
    if {key for key, c in catalog.items() if 'recovery' in c.tags} != EXPECTED.keys():
        raise ValueError('incomplete or unexpected recovery matrix')
    cases = [c for c, _ in select(catalog, 'regression')]
    inventory = json.loads((ROOT / 'tools/fixtures/legacy-cases.json').read_text())
    counts = Counter('device' if 'device' in c.requires else 'offline' for c in cases)
    pending = sum(row['state'] != 'verified' for group in inventory.values() for row in group)
    return (f'### Regression plan · registration only\n\n'
            f'{len(cases)} default cases ({counts["offline"]} offline, {counts["device"]} device). '
            f'{len(catalog) - len(cases)} opt-in cases. {pending} legacy comparisons pending.\n\n'
            'Device and opt-in cases were not run. The Android test APK is built for compilation checks only.')


def summary(env, directory):
    lines = ['### Unit tests', '', '| Suite | Passed | Failed | Skipped |', '| --- | ---: | ---: | ---: |']
    valid = True
    for name, key in [('Python', 'CI_PYTHON'), ('JVM', 'CI_ANDROID')]:
        state = env.get(key)
        if state not in ('success', 'failure'):
            lines.append(f'| {name} | Not run | — | — |')
            continue
        try:
            counts = (json.loads(env.get('CI_PYTHON_COUNTS', '')) if key == 'CI_PYTHON'
                      else junit_counts(directory.glob('TEST-*.xml')))
            passed, failed, skipped = counts
            if not all(type(n) is int and n >= 0 for n in counts) or not sum(counts):
                raise ValueError
            lines.append(f'| {name} | {passed} | {failed} | {skipped} |')
            if failed or not passed:
                valid = False
        except (ValueError, TypeError, KeyError, OSError, ElementTree.ParseError):
            lines.append(f'| {name} | No valid report | — | — |')
            valid = False

    lines.extend(['', '### CI steps', '', '| Check | Result |', '| --- | --- |'])
    for key, title in [('CI_GM', 'GM runtime generation'), ('CI_JS', 'Node.js VM and GM'),
                       ('CI_CHROME', 'Desktop Chrome'), ('CI_PYTHON', 'Python runner'),
                       ('CI_DOCS', 'README links'), ('CI_INVENTORY', 'Legacy inventory'),
                       ('CI_RUST', 'Rust filter'), ('CI_ANDROID', 'Gradle tests, Lint and APK builds'),
                       ('CI_APK', 'APK libraries, scripts and licenses')]:
        status = {'success': 'Passed', 'failure': 'Failed', 'cancelled': 'Cancelled'}.get(env.get(key), 'Not run')
        lines.append(f'| {title} | {status} |')
        if status != 'Passed':
            valid = False
    try:
        lines.extend(['', plan_summary()])
    except (ValueError, SyntaxError, KeyError, OSError, TypeError):
        lines.extend(['', '**Regression plan validation failed.**'])
        valid = False
    return '\n'.join(lines) + '\n', valid


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--python-tests', action='store_true')
    if parser.parse_args().python_tests:
        return run_python_tests()
    text, valid = summary(os.environ, ROOT / 'app/build/test-results/testDebugUnitTest')
    if os.getenv('GITHUB_STEP_SUMMARY'):
        with Path(os.environ['GITHUB_STEP_SUMMARY']).open('a') as out:
            out.write(text)
    else:
        print(text, end='')
    return 0 if valid else 1


if __name__ == '__main__':
    raise SystemExit(main())
