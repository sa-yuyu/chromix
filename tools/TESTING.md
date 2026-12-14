# Chromix test runner

Run from the repository root with Python 3.10 or newer. Use JAVA_HOME or Java on PATH for Gradle, Cargo on PATH or in ~/.cargo/bin for Rust, and Node.js 22+ with built-in WebSocket for browser target observation. Use ADB, PATH, ANDROID_HOME or ANDROID_SDK_ROOT to select adb. Set ANDROID_SERIAL when multiple phones are connected. CHROMIX_CACHE_DIR optionally selects the directory of cached native libraries.

```sh
python3 tools/test --help
python3 tools/test fast --dry-run
python3 tools/test jvm --lint
python3 tools/test js --chrome
python3 tools/test func --oopif --restore-release
```

Device commands can replace installed APKs, force-stop Chrome, create local test tabs, and change settings. Use only an authorized, rooted test phone with Chromix enabled for stable Chrome. Record the original module state and settings first. A dry run does not contact the device.

For func and full, --restore-release backs up the installed single APK for each package it will replace and checks the SHA-256 after reinstalling it, including on test failure. It does not build a replacement Release. Missing or split original packages are refused. Without this option installed APKs may remain changed. Restoration does not restore tabs or navigation history. Do not disconnect the phone during a run.

The OOPIF test temporarily enables site isolation via the Chrome command line. It refuses pre-existing command-line files or conflicting debug settings. It checks the built-in script and adblock tests and observes two distinct live iframe targets for the adblock fixture. Missing evidence fails the check. It does not prove exact execution counts or measure request latency. Functional reports are under build/reports/functional. Review reports for sensitive data before sharing.
