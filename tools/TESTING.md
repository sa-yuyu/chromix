# Chromix test runner

Run from the repository root with Python 3.10 or newer. Use JAVA_HOME or Java on PATH for Gradle, Cargo on PATH or in ~/.cargo/bin for Rust, and Node.js 22+ with built-in WebSocket for browser target observation. Use ADB, PATH, ANDROID_HOME or ANDROID_SDK_ROOT to select adb. CHROMIX_CACHE_DIR optionally selects the directory of cached native libraries.

Device commands use `tools/device_adb.py` to match exactly one `model:25060RK16C` entry in `adb devices -l`. It must be online (`device`). No serial or digest needs to be configured. Each command rechecks the list and uses `adb -s`. If the bound target changes during a regression, restart the run after reconnecting.

Run `python3 tools/test suite tabs` for the daily multi-tab matrix (no opener). Run `python3 tools/test check --tag opener` separately for retained and alternating opener navigation, popup scripts and GM continuity. Report both results: daily success does not cover opener. Explicit case IDs and the `window` comparison tag remain available. Stress and boundary runs keep their original mixed navigation.

```sh
python3 tools/test --help
python3 tools/test fast --dry-run
python3 tools/test jvm --lint
python3 tools/test js --chrome
python3 tools/test regression
python3 tools/test case tabs.pages.isolated
python3 tools/test check --tag phase2
python3 tools/test check --tag phase3
```

For the full userscript regression, run each group separately and keep all three reports.

```sh
python3 tools/test suite gm
python3 tools/test suite scripts
python3 tools/test check --tag opener
```

The `phase2` tag selects a subset. The default `regression` plan and its `full` alias omit the `opener` group. Check the plan with `--dry-run`. Report initial failures and reruns separately, including cleanup results. The two `tabs.newwindow` cases in the opener group check execution before the first page script.

Device commands can replace installed APKs, force-stop Chrome, create local test tabs, and change settings. Use only an authorized, rooted test phone with Chromix enabled for stable Chrome. A dry run does not contact the device.

## CI results

GitHub Actions runs the JavaScript VM and GM tests, Python regression tests, README link checks, migration inventory, Rust tests, native bridge checks, JVM tests, Lint and APK checks. It builds the Debug Android test APK for compilation coverage. Device tests and Chrome host scenarios run separately on an authorized phone.

The job summary shows Python and JVM counts from the current run, step outcomes and a separate inventory of registered scenarios. Missing or invalid reports from completed test steps fail the summary. A missing historical Chrome APK counts as a skipped JVM test. Run `PYTHONPATH=tools python3 -B -m regression.ci --python-tests` to reproduce the Python step locally.

For func, --restore-release backs up the installed single APK for each package it will replace and checks the SHA-256 after reinstalling it, including on test failure. It does not build a replacement Release. Missing or split original packages are refused. Without this option installed APKs may remain changed. Restoration does not restore tabs or navigation history. Do not disconnect the phone during a run.

`tabs.pages.isolated` temporarily enables site isolation and checks nested cross-process frames. The filtering matrix runs with `python3 tools/test check --tag phase3`. Device cases require an installed Debug APK matching the local build. Review sanitized reports in `build/reports/regression/<run-id>/`, including cleanup failures and cases that did not run.

## Updating the GM runtime

The APK and desktop tests load the same generated [GM script](../app/src/main/resources/io/github/chromix/userscripts/gm.js).
Edit [Android adapters](../userscripts/src/) and keep [upstream files](../userscripts/vendor/violentmonkey/) unchanged.
Run the following commands from the repository root.

```bash
npm ci --prefix userscripts --ignore-scripts --no-audit --no-fund
npm --prefix userscripts run build
npm --prefix userscripts run check
node tools/test_userscripts_timing.mjs --chrome
```

For an upstream update, run `npm --prefix userscripts run sync -- /path/to/violentmonkey v2.50.0` with the desired tag before building.
Review the source, license and build plugin changes. The importer reads the committed files from the tag.
CI checks source hashes, bundled modules, unbound names and reproducibility of the generated script.
After changing the bridge, run the device suites listed above and compare the same probe with the pinned Chrome extension.
