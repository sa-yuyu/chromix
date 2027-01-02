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

## Android device tests

Run `python3 -B tools/test android-test` for the complete suite. The runner passes `-e package io.github.chromix` to Android's instrumentation runner. This discovers the root package and its subpackages in one invocation and avoids scanning unrelated dependencies during startup. Keep new tests under that root. Check class coverage and the final test count against the current sources. A filtered run such as `python3 -B tools/test android-test --filter ModuleStringsDeviceTest` only covers the selected class.

## Native library checks

Run `python3 -B tools/test cpp --all` to check the cached samples discovered by the runner. Inspect the [native tests](../app/src/test/cpp/devtools_native_test.cpp) for the input used by each assertion. `CHROME_VERIFIED_LIBRARY` checks a build with an existing reference. `CHROME_DYNAMIC_RESTORE_LIBRARY` exercises dynamic restore lookup. The separate `CHROME_DEVTOOLS_LIBRARY` check expects the historical 158.0.8127.42 sample. Report a missing input as skipped and a failed assertion as failed, with the exact build and variant. Keep those results separate from device results for the current browser.

## Userscript regression

For the full userscript regression, run each group separately and keep all three reports.

```sh
python3 tools/test suite gm
python3 tools/test suite scripts
python3 tools/test check --tag opener
```

The `phase2` tag selects a subset. The default `regression` plan and its `full` alias omit the `opener` group. Check the plan with `--dry-run`. Report initial failures and reruns separately, including cleanup results. The two `tabs.newwindow` cases in the opener group check execution before the first page script.

To check a specific change, run `python3 tools/test case <id>` with an ID from this table. Use a matching Debug APK on the authorized phone.

| Case | What to verify |
| --- | --- |
| [browser.navigation.warm](test_warm_navigation.py) | The fixture temporarily disables other enabled scripts and restores them on exit. Check `isolatedScripts` in both reports. Only the scope allowing subframes should add a wait on the unmatched page. |
| [gm.network.body_port](regression/suites/gm/test_body_port.py) | The top document and cross-site child each reuse their own port. Check concurrent transfers, byte integrity, port closure and CDP fallback after a rejected handshake. The server must see each request once. |
| [scripts.documents.late_frames](regression/suites/scripts/test_late_frames.py) | Install only the fixture’s late content script. Verify one run and one GM reply in each matching frame, no top-level execution and an observed nested cross-process iframe. |
| `gm.values.capacity` and `scripts.compat.restart` | Check long keys, rejection of an oversized batch and persistence after restarting Chrome. |
| `gm.files.downloads` | Check a 4 MiB Blob plus a one-byte tail, a 33 MiB HTTP file plus one byte, progress, cancellation, and saved file digests. |
| `gm.files.large` | Run separately with 1 GiB of free space. Check one HTTP download and one local Blob of 256 MiB plus one byte each. Verify increasing Blob progress, the 250 ms rate limit for intermediate updates, final byte count, saved file digests and cleanup. |
| `gm.native.actions` | Route a command beyond the first 50 entries to the correct frame. This case uses a Debug probe. Check panel pagination separately. |

Device commands can replace installed APKs, force-stop Chrome, create local test tabs, and change settings. Use only an authorized, rooted test phone with Chromix enabled for the selected Chrome package. A dry run does not contact the device.

If a hard interruption prevents warm navigation cleanup, the next run refuses to overwrite the `chromix_warm_scripts` snapshot. Confirm no run is active, stop Chrome and use the matching test APK's `ColdStartFixture` with `warm-remove` and the snapshot's `fixture=1` ID under the database owner's UID. This restores saved script flags and removes the fixture in one transaction.

For `browser.navigation.warm`, compare `waitsBeforeUnmatched` with the final wait count. With one warm round, both scopes require five waits before the last page. The unmatched page adds one wait for the subframe scope and zero for `@noframes`. Also check the document, GM request and history assertions in every row. The case runs on Stable.

### First script in a popup

For `tabs.newwindow.opener` and `tabs.newwindow.mixed`, require the first inline script in the destination document to observe exactly one marker. Check the opener relationship, document GET count and history separately. A registration acknowledgment, debugger pause or successful GM request later in the document cannot establish first-script execution.

When evaluating a debugger probe, distinguish the initial blank document from the destination by matching the paused script to the local fixture. Record whether evaluation completed before the safety timeout, how many pauses resumed, and what the page read. Keep missing document requests, delayed responses, unrelated pauses and interrupted runs separate. Compare with a resume-only case and a `noopener` page. Keep the original regression verdict until the module itself passes.

### Choosing checks by component

| Change | What to check |
| --- | --- |
| [Script registration plan](../app/src/main/java/io/github/chromix/script/ScriptRegistrationPlan.java) and [result](../app/src/main/java/io/github/chromix/script/ScriptRegistrationResult.java) | Check replacement and rollback against the live registrations. Verify that one failed child target does not block healthy targets. Use `browser.navigation.warm` on Stable and `scripts.documents.late_frames` on both browsers to distinguish early registration from late injection. |
| [Value confirmations](../app/src/main/java/io/github/chromix/script/ScriptValueWriters.java) | Check the writing instance and applied revision, including separate frames running the same script. Use `scripts.compat.values_independent` to check that another script's preparation failure does not block a healthy writer. |
| [Initial frame tree](../app/src/main/java/io/github/chromix/adblock/AdBlockInitialRequests.java) and [early resources](../app/src/main/java/io/github/chromix/adblock/AdBlockEarlyResources.java) | Test browser Fetch before the child tree arrives and resource requests before document ownership is known. Verify timeout, detachment and navigation separately. |
| [Request delivery](../app/src/main/java/io/github/chromix/adblock/AdBlockRequestDelivery.java) and [session cleanup](../app/src/main/java/io/github/chromix/adblock/AdBlockSessionCleanup.java) | Check pending and sent quotas separately. A stale acknowledgment must not finish a new request with a reused ID. Use `adblock.lifecycle.frames` and `adblock.lifecycle.disabled` to verify release. |

### Comparing stable Chrome and Chrome Beta

Stable Chrome (`com.android.chrome`) remains the default. Use the same local Debug build and matching Android test APK for both runs. The `dual_chrome` tag selects 19 local cases. A Beta plan containing any other case is rejected before device discovery.

| Cases | Expected evidence |
| --- | --- |
| `scripts.compat.values_start`, `scripts.compat.values_page`, `scripts.compat.values_end`, `scripts.compat.values_independent` | Check the first read after immediate navigation, deletion, reinsertion order and the next write. Cover content at document start and end, page at document start, and an unrelated dependency failure. Select all four with `--tag values_navigation`. |
| `scripts.compat.sync`, `scripts.compat.restart` | Check both tabs' listener order and remote flags after a rejected batch followed by a successful write. Check persistence separately across a browser restart. |
| `scripts.compat.cross_history` | Navigate from `127.0.0.1` to `localhost`, then back and forward. Each page must load once. Require independent `pageshow.persisted` events and GM reads and writes in both original documents. Check `lifecycle` and `persisted=2` in the `compatibility` event. |
| `scripts.compat.fallback` | Keep the phone unlocked with only the selected browser in the foreground for the tap. The control and its same-origin popup must each run once and share GM values. Check `realms` in the `compatibility` event for `page` followed by `content`. The popup must retain its opener and cannot see the page marker. |
| `scripts.documents.late_frames`, `scripts.documents.churn` | Check late injection, GM replies and short-lived frames. |
| `adblock.frames.filter`, `adblock.frames.both`, `adblock.frames.scripts`, `adblock.frames.neither`, `adblock.frames.degraded` | Cover all four script and filtering combinations. With filtering off, require ad requests and execution, unchanged page and top-level Worker parameters, and the expected script count in each frame. Disabling Page restore still requires blocking and parameter removal. |
| `adblock.external.workers`, `adblock.external.disabled` | Each of the four documents must start one dedicated Worker and receive one reply. Check parameter removal with filtering enabled and preservation with filtering disabled. Select the pair with `--tag external_workers`. |
| `adblock.lifecycle.frames`, `adblock.lifecycle.disabled` | Check frame teardown and connection state with filtering on and off. |

```sh
python3 -B tools/test check --tag dual_chrome --chrome-package com.chrome.beta --dry-run
python3 -B tools/test check --tag dual_chrome --chrome-package com.android.chrome
python3 -B tools/test check --tag dual_chrome --chrome-package com.chrome.beta
python3 -B tools/test check --tag values_navigation --chrome-package com.chrome.beta
python3 -B tools/test case scripts.compat.sync --chrome-package com.chrome.beta
python3 -B tools/test case scripts.compat.cross_history --chrome-package com.chrome.beta
python3 -B tools/test case scripts.compat.fallback --chrome-package com.chrome.beta
python3 -B tools/test case adblock.frames.scripts --chrome-package com.chrome.beta
python3 -B tools/test case adblock.frames.neither --chrome-package com.chrome.beta
```

Run one browser at a time. The runner only stops the selected package. It verifies that the browser PID owns the listening DevTools socket, checks the installed version against CDP, and shares that forward with frame observers. The restart case binds again after relaunch. If ownership cannot be verified, the run is blocked. Keep separate report directories and check the package in `plan.json`, the version and socket type in `events.jsonl`, and both `summary.json` and `cleanup.json` before comparing results.

To check both complete runs offline, pass the original report directories in Stable then Beta order. Replace the two run IDs with the directory names printed by the runner.

```sh
PYTHONPATH=tools python3 -B -m regression.dual_chrome_report \
  build/reports/regression/STABLE_RUN_ID build/reports/regression/BETA_RUN_ID
```

The check reads the plan, summary, cleanup and events without contacting the device. Each run must cover the current `dual_chrome` selection exactly once, with passing results and successful cleanup. It checks the approved model, ABI and module digest across runs, and the browser APK digests within each run. Each case needs one DevTools connection matching the selected package and installed version. `scripts.compat.restart` needs two and a confirmed restart. Missing or inconsistent evidence returns a nonzero exit code. The output omits device identifiers and raw events. The reports cannot establish a unique physical device or repeat the browser assertions.

The offline check also compares these ad filtering records for each browser.

- `adblock.lifecycle.frames` and `adblock.lifecycle.disabled` must show consistent frame sessions, initial and final scriptlet counts, and the original pause count at release (`released` when enabled, `absent` when disabled). The enabled case needs a healthy native bridge and successful `native_bridge` and `cleanup` execution records. The check reuses `verify_bridge` for the two generations of live frames. Short-lived frames can change the totals. Read `inherited`, `pageSeeded` and `pageSkipped` separately. `Page unavailable` means the run provides no confirmation of Page restoration. With filtering off, both Page counters must be zero.
- `adblock.external.workers` and `adblock.external.disabled` must show one Worker request per document, a successful reply and the expected tracking parameter count with filtering on and off.
- `adblock.frames.filter` and `adblock.frames.degraded` must show the requested mode, two cross-process targets, all four frame reports, ad blocking, control and exception requests, and parameter removal for pages and the top-level Worker. Normal mode requires early scriptlet hits in every frame. Forced degradation still requires top and same-origin hits. The output shows the actual `cross` and `nested` results independently for each browser. The degraded case records the requested mode and observations but has no separate native Page counters.

A final document assertion failure still triggers the lifecycle release check after browser and tab verification. In `events.jsonl`, `lifecycle_error` records the failing stage (`documents` or `release`) in order. A later `released` event confirms the connection state only. The case retains the original failure.

## CI results

GitHub Actions checks GM runtime generation, runs the Node.js VM and GM tests, then runs six pages in headless desktop Chrome. Each step has its own result. CI also runs Python regression tests, README link checks, migration inventory, Rust tests, native bridge checks, JVM tests, Lint and APK checks. It builds the Debug Android test APK for compilation coverage. Android Chrome host scenarios run separately on an authorized phone.

The [APK check](check_adblock_apk.py) runs on Debug and on Release when built. It checks for both native libraries, compares packaged scripts and their licenses byte for byte with the checkout, and rejects obsolete resources. Ordinary builds upload one APK bundle with checksums. Publication also uploads a dedicated bundle containing Release for stable versions or both APKs for pre-releases. Manual pre-releases use a separate concurrency group so a push to the same branch can proceed independently.

The job summary shows Python and JVM counts from the current run, step outcomes and a separate inventory of registered scenarios. Missing or invalid reports from completed test steps fail the summary. A missing historical Chrome APK counts as a skipped JVM test. Run `PYTHONPATH=tools python3 -B -m regression.ci --python-tests` to reproduce the Python step locally.

For func, --restore-release backs up the installed single APK for each package it will replace and checks the SHA-256 after reinstalling it, including on test failure. It does not build a replacement Release. Missing or split original packages are refused. Without this option installed APKs may remain changed. Restoration does not restore tabs or navigation history. Do not disconnect the phone during a run.

`tabs.pages.isolated` temporarily enables site isolation and checks nested cross-process frames. The filtering matrix runs with `python3 tools/test check --tag phase3`. Device cases require an installed Debug APK matching the local build. Review sanitized reports in `build/reports/regression/<run-id>/`, including cleanup failures and cases that did not run.

## Updating the GM runtime

Gradle and the desktop tests both load [gm.js](../app/src/main/resources/io/github/chromix/userscripts/gm.js). The Android build packages the checked-in file directly. Run these commands from the repository root. CI uses Node.js 24.

[userscripts.js](../app/src/main/resources/io/github/chromix/userscripts.js) and [script-port.js](../app/src/main/resources/io/github/chromix/script-port.js) are separate resources. [ScriptTemplates](../app/src/main/java/io/github/chromix/script/ScriptTemplates.java) assembles them with the GM runtime. For template changes, check the [desktop assembly](test_userscripts_timing.mjs), run `python3 tools/test js --chrome` and verify the rebuilt APK with the [APK check](check_adblock_apk.py).

Install the build dependencies once and repeat when the [lockfile](../userscripts/package-lock.json) changes.

```bash
npm ci --prefix userscripts --ignore-scripts --no-audit --no-fund
```

Edit the [Android adapters](../userscripts/src/). After changing a build input, regenerate the script and check it before building the APK.

```bash
npm --prefix userscripts run build
npm --prefix userscripts run check
node tools/test_userscripts_timing.mjs --chrome
```

To verify an existing checkout, run `check` first. The [build script](../userscripts/scripts/build.cjs) verifies upstream hashes, imported web modules and unbound names. In check mode it compares the output with the tracked script without writing it. Commit the changed inputs and generated script together. The `--chrome` command runs both test groups locally. CI runs the same command without flags for Node.js and with `--chrome-only` for the browser. The browser step requires `google-chrome` on PATH.

**Updating Violentmonkey.** Use a local upstream Git checkout and a reviewed version tag. Replace the example path and tag when upgrading.

```bash
npm --prefix userscripts run sync -- /path/to/violentmonkey v2.50.0
```

The importer reads the paths listed in [SHA256SUMS](../userscripts/vendor/violentmonkey/SHA256SUMS) from the tagged commit and updates the files, hashes and [revision](../userscripts/vendor/violentmonkey/REVISION). Review the changes to the Babel plugin, common utilities and license before rebuilding. Check the [third-party notices](../THIRD_PARTY_NOTICES.md), [bundled license](../app/src/main/assets/licenses/violentmonkey.txt) and both READMEs against the imported version.

After changing the bridge, run the three device groups above on the same APK. Compare the same probe and grants with the matching Chrome extension. Record the injection world, run phase, differences and missing observations.
