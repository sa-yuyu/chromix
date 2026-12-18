# chromix

[简体中文](README.md) | **English**

chromix is an LSPosed module that adds userscripts, Rust-based ad blocking, external download managers, and network privacy controls to the official Google Chrome app for Android (`com.android.chrome`).

**Current device-tested build: Chrome Stable `159.0.8154.107` for Android (`arm64-v8a`).** See [Chrome compatibility](#chrome-compatibility) for other versions.

## Features

### 1. Userscripts

- Open a `.user.js` link on a site such as Greasy Fork to preview and install the script. You can also import local files, edit scripts with syntax highlighting, enable them per site, and add custom exclusions.
- The runtime uses [Violentmonkey 2.50.0 JavaScript sources](userscripts/vendor/violentmonkey/src/injected/web) with Android adapters for common `GM_*` and `GM.*` APIs, including storage, cross-origin requests, downloads, clipboard access, notifications, tabs, menus, and cookies. It supports `document-start`, `document-body`, `document-end`, and `document-idle`, page and isolated worlds, and same-origin and cross-origin iframes.
- Calling `GM.setValue('key', undefined)` clears the key so `GM.getValue('key', fallback)` returns the fallback. Batch writes and legacy `GM_*` calls follow the same rule. Passing `null` stores that value. Batch writes update the current page and notify listeners in order. If a later value fails to serialize, the batch is never saved, but earlier changes remain visible on that page.
- `GM.xmlHttpRequest` and `GM.download` resolve on load and reject on error. Use `onabort`, `ontimeout`, or `onloadend` for cancellation and timeouts, which leave the Promise pending. `GM.xmlhttpRequest` and `GM_xmlhttpRequest` return a plain object with an `abort()` method.
- Sandboxed scripts can use `cloneInto`, `createObjectIn`, and `exportFunction` without extra grants. As in Violentmonkey on Chrome, `cloneInto` returns the original reference. `@grant none` disables these helpers.
- Scripts without `@run-at` now default to `document-end`. Set `@run-at document-idle` to keep the previous asynchronous scheduling. The default injection mode is `auto`: scripts run in the page world first, with a fallback to an isolated world when possible. `@sandbox DOM` selects the isolated world. An explicit `@inject-into` takes precedence.
- XHR and HTTP(S) downloads accept request bodies up to 16 MiB, including multipart encoding. A positive `timeout` includes time spent reading the upload stream. These APIs do not support `cookiePartition`. Any value other than `null` or `undefined` causes an error before the request is sent. Omit the option only if your script does not require partition selection.
- `GM_download` and `GM.download` allow up to 256 MiB per file, including local Blob and File inputs. The default and `uniquify` keep the original and save a separate copy. `saveAs` opens the system picker. `prompt` and `overwrite` are unsupported.
- Script names and descriptions follow the interface language without changing script identity. Relative `@require` and `@resource` URLs resolve against the saved installation URL. Without one, use absolute HTTP(S) URLs or `data:` URLs. The last declaration of a resource name wins.

### 2. Ad blocking

chromix uses adblock-rust 0.13.6 for network filtering, query parameter removal, document Content Security Policy (CSP), and static element hiding. It includes an element picker and Brave scriptlets that run in the page's main world, including `set-constant`, `json-prune`, and `abort-on-property-read`. Upgrading to the Rust engine clears the previous engine's subscriptions and download cache. [Bundled resources and versions](adblock-rust/resources/brave/README.md)

When chromix first creates the ad blocking configuration, it selects subscriptions using the region of Android's preferred system locale. All regions start with EasyList, AdGuard Mobile Ads, and uBlock filters selected. Mainland China (CN) also gets AdGuard Chinese. You can enable EasyPrivacy and AdGuard Cookie Notices manually. Ad blocking starts turned off, and uBlock filters is the only built-in subscription trusted by default.

Resetting built-in subscriptions restores your region's default lists and settings while preserving custom subscriptions. Backups include only custom subscriptions. Both merge and replace restores preserve the device's built-in subscription settings.

On Chrome 158.0.8127.107 for Android arm64, device tests confirmed that chromix can remove query parameters from HTTP requests made by dedicated Workers. On this version, WebSocket handshakes do not trigger a CDP Fetch pause event, so chromix cannot enforce `$websocket` rules during the handshake.

### 3. Chrome integration

Set your homepage in Chrome under **⋮ → Settings → Homepage**, then choose the options below under **⋮ → Settings → chromix → Chrome settings**. Both startup and the **+** button use Chrome’s homepage, so you only need to enter the address once.

- **Open homepage on startup**: When Chrome isn’t running, tapping its icon on the home screen opens your homepage. If Chrome’s homepage is off, the New Tab page opens instead. Links from other apps still open their target URLs.
- **Keep previous tabs**: Only applies when **Open homepage on startup** is on. **Previous regular tabs won’t reopen by default.** Turn this on to keep them alongside your homepage. Turning it off doesn’t clear browsing history.
- **Open homepage with the + button**: Tap **+** next to the address bar, at the top of the tab switcher, or in a tab group to open your homepage in a new tab. This works independently of the startup option and leaves Incognito tabs unchanged.
- **Show only shortcuts you add** is off by default. Turn it on to hide suggested sites and pin icons on the New Tab page. Your shortcuts stay pinned and the Add shortcut button remains available. Turn it off to show pin icons again. Browsing history and address bar suggestions stay unchanged.

- Forward web downloads to an external download manager such as ADM, 1DM, or Aria2. You can switch back to the system downloader at any time.
- Block non-proxied WebRTC UDP to prevent IP address leaks, or disable QUIC to make Chrome fall back to TCP. These controls use native Chromium preferences and apply to regular and Incognito tabs independently of script injection.
- Access chromix from Chrome Settings, the site controls to the left of the address bar, or the page's `⋮` menu. The interface follows Material Design 3 and supports light and dark themes.

### 4. Backup and restore

Export userscripts, ad blocking, and Chrome settings to a ZIP archive with a manifest. When restoring, preview the archive, select the sections to import, and choose whether to replace or merge existing data.

## Requirements

| Component | Requirement |
| --- | --- |
| Browser | Google Chrome Stable (`com.android.chrome`) |
| Device ABI | `arm64-v8a` |
| Android | Android 9 or later (`minSdk 28`) |
| Xposed framework | LSPosed (API 102) |

### Chrome compatibility

New compatibility work targets only the latest stable Chrome release for Android. Previously verified builds retain existing support without feature backports. Beta and Dev are for development testing only.

Device tests confirmed cold-start tab restoration, download confirmation, and userscript inheritance in cross-process iframes on every build listed below.

| Full Chrome version | Status | Page state restoration for ad-blocking scriptlets in cross-process iframes |
| --- | --- | --- |
| `159.0.8154.107` | Current | Supported |
| `159.0.8154.80` | Verified | Supported |
| `159.0.8154.58` | Verified | Supported |
| `158.0.8127.125` | Legacy | Supported |
| `158.0.8127.107` | Legacy | Disabled |

**Compatibility is not guaranteed for unlisted versions, even if only the patch number differs.** chromix locates Java entry points automatically, but checks the Chrome native library's Build ID and internal structure for each native feature. If a check fails, only the affected feature falls back or is disabled. For example, without Page state restoration, ad-blocking scriptlets in cross-process iframes may run after the page's first script.

## Getting started

1. Download and install an APK from **Releases**. Choose a stable release or a development pre-release.
2. Enable **chromix** in **LSPosed Manager**. Select only **Chrome** (`com.android.chrome`) in the module scope.
3. After enabling the module for the first time or updating its APK, force-stop Chrome and reopen it.
4. Open **⋮ → Settings → chromix** for all settings. For controls specific to the current page, open the site controls to the left of the address bar or the **⋮** menu, then choose **Userscripts** or **Ad blocking**.

## Usage notes

- **Before disabling or uninstalling chromix**, turn off any WebRTC or QUIC overrides under **Settings → chromix → Chrome settings** to restore Chrome's native defaults.
- **Incognito mode.** Userscripts and ad blocking apply only to regular tabs by default. The native WebRTC and QUIC settings apply to both regular and Incognito tabs.
- **Troubleshooting.** If an integration stops working after a Chrome update, open **Settings → chromix → Debug** and check **Hook status** and **Module log**.

## Building from source

The Android build requires JDK 21, the Android SDK, NDK 27.2.12479018, and the Rust Android arm64 target.

```bash
rustup target add aarch64-linux-android
cargo test --locked --manifest-path adblock-rust/Cargo.toml
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
python3 tools/check_adblock_apk.py app/build/outputs/apk/debug/app-debug.apk
```

## License

chromix is licensed under the [GNU General Public License v3.0 or later](LICENSE.txt). Third-party components and their licenses are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
