<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" width="88" alt="chromix icon" />
  <h1>chromix</h1>
  <p>An LSPosed module bringing userscripts, Rust-powered ad blocking, and browser enhancements to Google Chrome on Android</p>
  <p>
    <a href="https://github.com/sa-yuyu/chromix/releases"><img src="https://img.shields.io/github/v/release/sa-yuyu/chromix?include_prereleases&style=flat-square&label=Release" alt="Release" /></a>
    <a href="https://github.com/sa-yuyu/chromix/releases"><img src="https://img.shields.io/github/downloads/sa-yuyu/chromix/total?style=flat-square&label=Downloads" alt="Downloads" /></a>
    <a href="https://github.com/sa-yuyu/chromix/actions/workflows/build.yml"><img src="https://img.shields.io/github/actions/workflow/status/sa-yuyu/chromix/build.yml?style=flat-square&label=CI" alt="CI" /></a>
    <img src="https://img.shields.io/badge/Android-9%2B%20(arm64--v8a)-3DDC84?style=flat-square" alt="Android 9+" />
    <img src="https://img.shields.io/badge/LSPosed-API%20102-6750A4?style=flat-square" alt="LSPosed API 102" />
    <a href="LICENSE.txt"><img src="https://img.shields.io/github/license/sa-yuyu/chromix?style=flat-square" alt="License" /></a>
  </p>
  <p>
    <a href="README.md">简体中文</a> · <strong>English</strong>
  </p>
  <p>
    <a href="https://github.com/sa-yuyu/chromix/releases">Download APK</a> ·
    <a href="#quick-start">Quick start</a> ·
    <a href="#chrome-compatibility">Chrome builds</a> ·
    <a href="https://github.com/sa-yuyu/chromix/issues">Issues</a>
  </p>
</div>

## Features

- **Userscripts**: Powered by the [Violentmonkey 2.50.0](userscripts/vendor/violentmonkey/src/injected/web) runtime, with full support for common GM APIs, page/isolated worlds, and same/cross-origin iframes.
- **Rust Ad Blocking**: Built-in `adblock-rust` engine for network filtering, query-parameter stripping, CSP injection, cosmetic hiding with an element picker, and [Brave scriptlets](adblock-rust/resources/brave/README.md).
- **Homepage & New Tab Enhancements**: Native Chrome settings integration for opening your homepage on startup.
- **Bottom Toolbar & Bottom Address Bar**: Restores Chrome’s Settings → Appearance → Toolbar option on phones. Each bar can independently enable the tab panel and custom menu.
- **QR Scanner**: Optionally replace the Google Lens button in the address bar and new tab page of regular tabs with an offline QR code scanner.
- **Custom Search Engines**: Unlocks Chrome’s native search engine and site search manager, plus an address bar icon dropdown for temporarily switching the default search engine.
- **External Downloaders & Network Controls**: Forward web downloads to external managers such as ADM, 1DM, or Aria2, and toggle native **Disable WebRTC** (blocks non-proxied UDP) and **Disable QUIC** (falls back to TCP).

## Quick start

**Requirements**: Android 9+ (`arm64-v8a`), LSPosed (API 102), and Google Chrome Stable (`com.android.chrome`).

1. Download and install an APK from [Releases](https://github.com/sa-yuyu/chromix/releases) (stable for daily use, pre-release for upcoming features).
2. Enable **chromix** in **LSPosed Manager** with scope limited to **Chrome** (`com.android.chrome`).
3. Force-stop and reopen Chrome, then manage all features under **⋮ → Settings → chromix**.

> [!IMPORTANT]
> **Ad blocking starts turned off.** Enable the ad filtering switch in **Settings → chromix → Module settings** before use.

> [!WARNING]
> **Before disabling or uninstalling chromix**, turn off any enabled **Disable WebRTC** or **Disable QUIC** overrides under **Module settings → Chrome settings** to restore Chrome’s native defaults.

## Chrome compatibility

chromix locates and verifies Java and native entry points at runtime and keeps caches separate for each build. If a check fails, the affected feature is disabled or uses an available fallback, such as script injection over CDP.

We recommend Chrome Stable for daily use. Beta and Dev share the same lookup logic. See [Stable and Beta regression coverage](tools/TESTING.md#comparing-stable-chrome-and-chrome-beta) for the scope of testing.

The following Stable builds (`arm64-v8a`) have passed device verification.

- `159.0.8154.112`, `159.0.8154.107`, `159.0.8154.80`, `159.0.8154.58`
- `158.0.8127.125`, `158.0.8127.107`

## Limitations & FAQ

<details>
<summary><strong>Userscript compatibility & known limitations</strong></summary>

- On Chrome `159.0.8154.107` / `159.0.8154.112`, new windows retaining `window.opener` may miss `document-start` userscript injection.
- GM storage is capped at **8 MiB** per script (including keys and encoded values).
- Request bodies for XHR and HTTP(S) downloads are capped at **16 MiB**; XHR responses are capped at **64 MiB** for HTTP(S) and **16 MiB** for decoded `data:` URLs.
- Userscript downloads auto-rename on filename conflicts; `prompt` and `overwrite` are unsupported.
- `$websocket` handshake blocking is not supported.

</details>

<details>
<summary><strong>Missing controls, troubleshooting & diagnostic reports</strong></summary>

- **The first launch after an update can take longer.** When Chrome needs a new scan, chromix tries to delay tab restoration and opening external links for up to five seconds while it scans and installs hooks. A chromix startup screen may appear during this time. If the wait expires, startup continues while the scan finishes in the background. Later launches usually reuse the cached results.
- **If controls are missing**, wait a few seconds and reopen **⋮**. Look for **Userscripts** and **Ad blocking** in the menu and **chromix** under **⋮ → Settings**. If you opened a link from another app, check again by opening Chrome from its app icon.
- **If the controls still do not appear**, check that you are using Chrome Stable and that chromix is enabled in LSPosed with Chrome in scope. Force-stop Chrome and reopen it from its app icon. You can also use **chromix app home → Module settings**, which opens the built-in settings page if Chrome’s settings entry is unavailable.
- **Logs & status**: Check **Hook status**, **Module log**, and **Network request log** (current process only) under **Module settings → Debugging**, or view script output via **Userscripts → ⋮ → Script log**.
- **Filing an issue**: Export a report via **Module log → ⋮ → Export diagnostic report** (or tap **Copy report** on the Hook status page) and attach the timestamp and repro steps on [Issues](https://github.com/sa-yuyu/chromix/issues). Review script logs for private data before sharing.

</details>

<details>
<summary><strong>Building from source & testing</strong></summary>

Requires JDK 21, Android SDK, NDK 27.2.12479018, and the Rust `aarch64-linux-android` target. Regular builds bundle the checked-in [GM runtime](app/src/main/resources/io/github/chromix/userscripts/gm.js) with no Node.js required.

```bash
rustup target add aarch64-linux-android
cargo test --locked --manifest-path adblock-rust/Cargo.toml
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
python3 tools/check_adblock_apk.py app/build/outputs/apk/debug/app-debug.apk
```

After changing [userscripts/](userscripts/) build inputs, [regenerate and check the script](tools/TESTING.md#updating-the-gm-runtime). Run device regressions with [tools/test](tools/test); see [Userscript regression](tools/TESTING.md#userscript-regression) for details.

</details>

## Credits & License

- Built with inspiration and components from [Violentmonkey](https://github.com/violentmonkey/violentmonkey), [Brave / adblock-rust](https://github.com/brave/adblock-rust), and [LSPosed](https://github.com/LSPosed/LSPosed).
- Licensed under the [GNU General Public License v3.0 or later](LICENSE.txt). Third-party notices are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
