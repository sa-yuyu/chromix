# chromix

[简体中文](README.md) · **English**

chromix is an LSPosed module for Google Chrome on Android. Install userscripts, block ads, send downloads to another app, and customize Chrome’s homepage, shortcuts and network settings.

[Releases](https://github.com/sa-yuyu/chromix/releases) · [Getting started](#getting-started) · [Chrome compatibility](#chrome-compatibility) · [Userscript compatibility](#userscript-compatibility) · [Building from source](#building-from-source)

## Getting started

You need Android 9 or later (`arm64-v8a`), LSPosed (API 102) and Google Chrome Stable (`com.android.chrome`). The current device-tested build is **`159.0.8154.107`**. Check your [full Chrome version](#chrome-compatibility) before installing.

1. Download and install an APK from [Releases](https://github.com/sa-yuyu/chromix/releases). Choose a stable release for everyday use or a pre-release to try features in development.
2. Enable **chromix** in **LSPosed Manager**. Select only **Chrome** (`com.android.chrome`) in the module scope.
3. After enabling the module for the first time or updating its APK, force-stop Chrome and reopen it.
4. Open **⋮ → Settings → chromix** to manage all features. For the current site, tap the **site controls** to the left of the address bar or the **⋮** menu, then choose **Userscripts** or **Ad blocking**.

**Ad blocking starts turned off.** Turn on the main switch in the chromix ad blocking settings to start filtering.

## Features

### Userscripts

Open a `.user.js` link on a site such as Greasy Fork to preview and install a script. You can also import local files, edit scripts with syntax highlighting, enable them per site and add exclusions. Script names and descriptions follow the interface language without changing script identity.

The runtime uses [Violentmonkey 2.50.0 JavaScript sources](userscripts/vendor/violentmonkey/src/injected/web) with Android adapters for storage, cross-origin requests, downloads, clipboard access, notifications, tabs, menus and cookies. It supports page and isolated worlds and both same-origin and cross-origin iframes. See [injection timing and API limits](#userscript-compatibility) for details.

### Ad blocking

chromix uses adblock-rust 0.13.6 to filter requests, remove query parameters, apply document Content Security Policy (CSP) and hide elements. Use the element picker to hide content manually. [Brave scriptlets](adblock-rust/resources/brave/README.md) such as `set-constant`, `json-prune` and `abort-on-property-read` run in the page’s main world.

On first setup, chromix selects built-in subscriptions based on the region of Android’s preferred system locale.

| Selection | Subscriptions |
| --- | --- |
| Selected in all regions | EasyList, AdGuard Mobile Ads, uBlock filters |
| Also selected in mainland China (CN) | AdGuard Chinese |
| Available to enable manually | EasyPrivacy, AdGuard Cookie Notices |

Only uBlock filters is trusted by default among the built-in lists. Resetting built-in subscriptions restores your region’s defaults and preserves custom subscriptions. Upgrading from the previous engine to the Rust engine clears the old engine’s subscriptions and download cache.

### Homepage and new tabs

Set your homepage under **⋮ → Settings → Homepage**, then choose how to open it under **⋮ → Settings → chromix → Chrome settings**. Startup and the **+** button share Chrome’s homepage address.

- **Open homepage on startup** opens your homepage when you launch Chrome from its icon while the browser is closed. If Chrome’s homepage is off, the New Tab page opens instead. Links from other apps still open their target URLs.
- **Keep previous tabs** applies when **Open homepage on startup** is on. **Previous regular tabs won’t reopen by default.** Enable this option to keep them alongside your homepage. Browsing history stays intact.
- **Open homepage with the + button** opens your homepage in a new tab when you tap **+** next to the address bar, at the top of the tab switcher or in a tab group. It works independently of the startup option and leaves Incognito tabs unchanged.
- **Show only shortcuts you add** is off by default. Turn it on to hide suggested sites and pin icons while keeping pinned shortcuts and the Add shortcut button. Turn it off to restore pin icons. Browsing history and address bar suggestions stay unchanged.

### Downloads and network settings

Forward web downloads to an external download manager such as ADM, 1DM or Aria2, or switch back to the system downloader. Userscript downloads have separate [size limits and file conflict rules](#userscript-compatibility).

The WebRTC setting blocks non-proxied UDP to reduce the risk of exposing your IP address. Disabling QUIC makes Chrome fall back to TCP. Both settings change native Chromium preferences and apply to regular and Incognito tabs.

**Before disabling or uninstalling chromix**, turn off any WebRTC or QUIC overrides under **Settings → chromix → Chrome settings** to restore Chrome’s defaults.

### Backup and restore

Export userscripts, ad blocking and Chrome settings to a ZIP archive with a manifest. Preview the archive, select the sections to restore, then choose whether to merge or replace existing data. Only custom subscriptions are exported. Both restore modes preserve the device’s built-in subscription settings.

## Chrome compatibility

Device tests confirmed cold-start tab restoration, download confirmation and userscript inheritance in cross-process iframes on the builds below. New compatibility work targets the latest stable Chrome release for Android. Older builds retain verified features. Beta and Dev are for development testing only.

| Full Chrome version | Status | Page state restoration for ad-blocking scriptlets in cross-process iframes |
| --- | --- | --- |
| `159.0.8154.107` | Current | Supported |
| `159.0.8154.80` | Verified | Supported |
| `159.0.8154.58` | Verified | Supported |
| `158.0.8127.125` | Legacy | Supported |
| `158.0.8127.107` | Legacy | Disabled |

**Compatibility is not guaranteed for unlisted builds, even if only the patch number differs.** chromix locates Java entry points automatically and checks the Chrome native library’s Build ID and internal structure for each native feature. If a check fails, the affected feature falls back or is disabled. Without Page state restoration, ad-blocking scriptlets in cross-process iframes may run after the page’s first script.

On Chrome `158.0.8127.107` for Android arm64, device tests confirmed query parameter removal for HTTP requests made by dedicated Workers. WebSocket handshakes on this build do not trigger a CDP Fetch pause event, so chromix cannot enforce `$websocket` rules during the handshake.

## Usage notes

- **Missing controls or problems after an update.** Check your full Chrome version and LSPosed scope, then force-stop and reopen Chrome. For diagnostics, open **Settings → chromix → Debug** and check **Hook status** and **Module log**.
- **Incognito mode.** Userscripts and ad blocking apply only to regular tabs by default.
- **New window timing.** On Chrome `159.0.8154.107`, a new window that retains its `opener` may execute the page’s first script before a `document-start` userscript.

## Userscript compatibility

<details>
<summary>Injection timing, sandbox and dependencies</summary>

- Supported run phases are `document-start`, `document-body`, `document-end` and `document-idle`. Scripts without `@run-at` default to `document-end`. Use `@run-at document-idle` for asynchronous scheduling.
- The default injection mode is `auto`. It tries the page world first and falls back to an isolated world when possible. `@sandbox DOM` selects the isolated world. An explicit `@inject-into` takes precedence.
- Sandboxed scripts can use `cloneInto`, `createObjectIn` and `exportFunction`. As in Violentmonkey on Chrome, `cloneInto` returns the original reference. `@grant none` disables these helpers.
- Relative `@require` and `@resource` URLs resolve against the saved installation URL. Without one, use absolute HTTP(S) URLs or `data:` URLs. The last declaration of a resource name wins.

</details>

<details>
<summary>Storage, network requests and downloads</summary>

- `GM.setValue('key', undefined)` clears the value, so `GM.getValue('key', fallback)` returns the fallback. Passing `null` stores that value. Batch writes and legacy `GM_*` calls follow the same rule.
- Batch writes update the current page and notify listeners in order. If a later value fails to serialize, the batch is never saved, but earlier changes remain visible on that page.
- The Promises returned by `GM.xmlHttpRequest` and `GM.download` resolve on load and reject on error. Cancellation and timeouts leave the Promise pending. Use `onabort`, `ontimeout` or `onloadend` to handle them. The lowercase-h variants `GM.xmlhttpRequest` and `GM_xmlhttpRequest` return a plain object with an `abort()` method.
- `GM.cookie.set` and `GM.cookie.delete` resolve to `null` on success. Omit `storeId` or pass the string `"0"` to access cookies within the script’s scope in the current regular profile.
- XHR and downloads share 8 active slots per page. Up to 56 more requests can wait, subject to a combined size limit. A positive `timeout` includes time spent reading the upload stream and waiting in the queue.
- XHR follows up to 20 redirects. HTTP(S) downloads follow up to 5. Passing a `FormData` object with no fields triggers an asynchronous error before the request is sent. Fields with empty values are valid.
- XHR reads `data:` URLs locally and limits decoded responses to **16 MiB**. XHR and HTTP(S) downloads accept request bodies up to **16 MiB**, including multipart encoding. Like Violentmonkey, these APIs ignore `cookiePartition`, `cookie`, `fetch`, `synchronous`, `redirect`, `nocache`, and `revalidate`. These options cannot select a cookie partition or prevent redirects.
- `GM_download` and `GM.download` allow up to **256 MiB** per file, including local Blob and File inputs. The default `uniquify` behavior keeps the original and saves a separate copy. `saveAs` opens the system picker. `prompt` and `overwrite` are unsupported. Successful HTTP(S) downloads return transfer details with `response` set to `null`.

</details>

## Building from source

The Android build requires JDK 21, the Android SDK, NDK 27.2.12479018, and the Rust Android arm64 target. Gradle packages the [GM runtime](app/src/main/resources/io/github/chromix/userscripts/gm.js) from the repository, so a regular Android build needs no Node.js installation.

```bash
rustup target add aarch64-linux-android
cargo test --locked --manifest-path adblock-rust/Cargo.toml
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
python3 tools/check_adblock_apk.py app/build/outputs/apk/debug/app-debug.apk
```

The [userscript project](userscripts/) keeps upstream Violentmonkey files separate from the Android adapters. After editing the GM runtime, [regenerate and test the script](tools/TESTING.md#updating-the-gm-runtime) before building the APK. Run device regressions from your computer with [tools/test](tools/test).

## License

chromix is licensed under the [GNU General Public License v3.0 or later](LICENSE.txt). Third-party components and their licenses are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
