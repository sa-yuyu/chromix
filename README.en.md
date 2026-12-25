# chromix

[简体中文](README.md) · **English**

chromix is an LSPosed module for Google Chrome on Android, providing userscripts, ad blocking, external downloader handoff, and homepage, shortcut, and network enhancements.

[Releases](https://github.com/sa-yuyu/chromix/releases) · [Getting started](#getting-started) · [Chrome compatibility](#chrome-compatibility) · [Userscript compatibility](#userscript-compatibility) · [Building from source](#building-from-source)

## Getting started

Requirements: Android 9+ (`arm64-v8a`), LSPosed (API 102), and Google Chrome Stable (`com.android.chrome`). Chrome **`159.0.8154.112`** is the latest verified build; check your [full Chrome version](#chrome-compatibility) before installing.

1. Install a stable or pre-release APK from [Releases](https://github.com/sa-yuyu/chromix/releases).
2. Enable **chromix** in **LSPosed Manager** with scope limited to **Chrome** (`com.android.chrome`).
3. Force-stop and reopen Chrome after enabling or updating the module.
4. Manage all features in **⋮ → Settings → chromix**; for per-site controls, tap the **site controls** left of the address bar or the **⋮** menu.

> **Note**: Ad blocking is off by default. Turn on the main switch in chromix ad blocking settings to start filtering.

## Features

- **Userscripts**: Preview and install `.user.js` links, import local files, edit with syntax highlighting, and configure per-site toggles/exclusions. Powered by [Violentmonkey 2.50.0 sources](userscripts/vendor/violentmonkey/src/injected/web) with Android adapters for common GM APIs, page/isolated worlds, and same/cross-origin iframes. See [known limitations](#userscript-compatibility).
- **Ad blocking**: Powered by adblock-rust 0.13.6 for request filtering, query-parameter stripping, CSP, element hiding/picker, and [Brave scriptlets](adblock-rust/resources/brave/README.md). Automatically selects regional built-in lists on first setup (EasyList, AdGuard Mobile Ads, trusted-by-default uBlock filters, plus AdGuard Chinese in CN; EasyPrivacy and AdGuard Cookie Notices can be enabled manually).
- **Homepage and new tabs**: Set your homepage in **⋮ → Settings → Homepage**, then configure in **chromix → Module settings → Chrome settings**:
  - **Open homepage on startup** / **Keep previous tabs** (previous regular tabs are not restored by default when startup homepage is enabled)
  - **Open homepage with the + button** (leaves Incognito tabs unchanged)
  - **Show only shortcuts you add** (hides suggested sites and pin icons; off by default)
  - **Multi-row shortcuts** (wraps shortcuts to screen width and supports >8 shortcuts on compatible builds; restart Chrome after toggling or updating Chrome; off by default)
- **Downloads and network**: Forward web downloads to external managers such as ADM, 1DM, or Aria2. Includes **Disable WebRTC** (blocks non-proxied UDP) and **Disable QUIC** (falls back to TCP) for both regular and Incognito tabs. **Turn both off before disabling or uninstalling chromix to restore Chrome defaults.**
- **Incognito mode**: Off by default. Individually enable ad blocking, userscripts, or external downloader in **Module settings → Incognito mode**; incognito block counts and module logs are never persisted.
- **Backup and restore**: Export userscripts, custom ad rules, and Chrome settings to a ZIP archive, then preview and merge or replace by section (preserves built-in subscription settings).

## Chrome compatibility

The following Android Chrome Stable (`arm64-v8a`) builds have passed device verification:

- `159.0.8154.112`, `159.0.8154.107`, `159.0.8154.80`, `159.0.8154.58`
- `158.0.8127.125`, `158.0.8127.107`

New compatibility work targets the latest stable release; Beta and Dev are for testing only. **Compatibility is not guaranteed for unlisted builds (even if only the patch number differs).** chromix locates native entry points dynamically with per-build caches and falls back to regular CDP if validation fails. `$websocket` handshake blocking is not supported.

## Troubleshooting and logs

- **Missing entry or post-update issues**: Verify your Chrome version and LSPosed scope, then force-stop and reopen Chrome. Check **Hook status** and **Module log** via **chromix app home → Module settings** (falls back to the built-in page if Chrome’s settings entry fails) or **Settings → chromix → Module settings → Debugging**.
- **Diagnostics**: Export environment, hook status, and events via **Module log → ⋮ → Export diagnostic report**, or tap **Copy report** on the Hook status page. Network request logs (current process only) and script logs (**Userscripts → ⋮ → Script log**) can be enabled on demand; review script logs for private data before sharing.

## Userscript compatibility

- On Chrome `159.0.8154.107` / `159.0.8154.112`, new windows retaining `window.opener` may miss `document-start` userscript injection.
- GM storage is capped at **8 MiB** per script (including keys and encoded values).
- Request bodies for XHR and HTTP(S) downloads are capped at **16 MiB**; XHR responses are capped at **64 MiB** for HTTP(S) and **16 MiB** for decoded `data:` URLs.
- Userscript downloads auto-rename on conflict; `prompt` and `overwrite` are unsupported.

## Building from source

Requires JDK 21, Android SDK, NDK 27.2.12479018, and the Rust Android arm64 target. Regular builds bundle the checked-in [GM runtime](app/src/main/resources/io/github/chromix/userscripts/gm.js) without needing Node.js.

```bash
rustup target add aarch64-linux-android
cargo test --locked --manifest-path adblock-rust/Cargo.toml
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
python3 tools/check_adblock_apk.py app/build/outputs/apk/debug/app-debug.apk
```

After editing [userscripts/](userscripts/) build inputs, [regenerate and check the script](tools/TESTING.md#updating-the-gm-runtime). Run device regressions with [tools/test](tools/test); see [Userscript regression](tools/TESTING.md#userscript-regression) for details.

## License

Licensed under the [GNU General Public License v3.0 or later](LICENSE.txt). See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for third-party notices.
