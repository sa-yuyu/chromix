# chromix

[简体中文](README.md) · **English**

chromix is an LSPosed module for Google Chrome on Android. Install userscripts, block ads, send downloads to another app, and customize Chrome’s homepage, shortcuts and network settings.

[Releases](https://github.com/sa-yuyu/chromix/releases) · [Getting started](#getting-started) · [Chrome compatibility](#chrome-compatibility) · [Userscript compatibility](#userscript-compatibility) · [Building from source](#building-from-source)

## Getting started

You need Android 9 or later (`arm64-v8a`), LSPosed (API 102) and Google Chrome Stable (`com.android.chrome`). Chrome **`159.0.8154.112`** passed the native compatibility checks. Check your [full Chrome version](#chrome-compatibility) before installing.

1. Download and install an APK from [Releases](https://github.com/sa-yuyu/chromix/releases). Choose a stable release for everyday use or a pre-release to try features in development.
2. Enable **chromix** in **LSPosed Manager**. Select only **Chrome** (`com.android.chrome`) in the module scope.
3. After enabling the module for the first time or updating its APK, force-stop Chrome and reopen it.
4. Open **⋮ → Settings → chromix** to manage all features. For the current site, tap the **site controls** to the left of the address bar or the **⋮** menu, then choose **Userscripts** or **Ad blocking**.

**Ad blocking starts turned off.** Turn on the main switch in the chromix ad blocking settings to start filtering.

## Features

### Userscripts

Open a `.user.js` link on a site such as Greasy Fork to preview and install a script. You can also import local files, edit scripts with syntax highlighting, enable them per site and add exclusions. Script names and descriptions follow the interface language without changing script identity.

The runtime uses [Violentmonkey 2.50.0 JavaScript sources](userscripts/vendor/violentmonkey/src/injected/web) with Android adapters for storage, cross-origin requests, downloads, clipboard access, notifications, tabs, menus and cookies. It supports page and isolated worlds and both same-origin and cross-origin iframes. See [known limitations](#userscript-compatibility) for details.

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

Set your homepage under **⋮ → Settings → Homepage**, then choose how to open it under **⋮ → Settings → chromix → Module settings → Chrome settings**. Startup and the **+** button share Chrome’s homepage address.

- **Open homepage on startup** opens your homepage when you launch Chrome from its icon while the browser is closed. If Chrome’s homepage is off, the New Tab page opens instead. Links from other apps still open their target URLs.
- **Keep previous tabs** applies when **Open homepage on startup** is on. **Previous regular tabs won’t reopen by default.** Enable this option to keep them alongside your homepage. Browsing history stays intact.
- **Open homepage with the + button** opens your homepage in a new tab when you tap **+** next to the address bar, at the top of the tab switcher or in a tab group. It works independently of the startup option and leaves Incognito tabs unchanged.
- **Show only shortcuts you add** is off by default. Turn it on to hide suggested sites and pin icons while keeping pinned shortcuts and the Add shortcut button. Turn it off to restore pin icons. Browsing history and address bar suggestions stay unchanged.
- **Multi-row shortcuts** is off by default. Enable it under **Settings → chromix → Module settings → Chrome settings → Startup and new tabs** to wrap shortcuts to the page width. Restart Chrome after changing this setting. On compatible builds you can keep adding shortcuts beyond eight. After a Chrome update, detection runs on first launch and may require one more restart. Turning the feature off restores horizontal scrolling and hides shortcuts beyond Chrome’s limit until you turn it back on. Chrome handles adding, editing, names and icons.

### Downloads and network settings

Forward web downloads to an external download manager such as ADM, 1DM or Aria2, or switch back to the system downloader. Userscript downloads have separate [file conflict rules](#userscript-compatibility).

The WebRTC setting blocks non-proxied UDP to reduce the risk of exposing your IP address. Disabling QUIC makes Chrome fall back to TCP. Both settings change native Chromium preferences and apply to regular and Incognito tabs.

**Before disabling or uninstalling chromix**, turn off any WebRTC or QUIC overrides under **Settings → chromix → Module settings → Chrome settings** to restore Chrome’s defaults.

### Backup and restore

Export userscripts, ad blocking and Chrome settings to a ZIP archive with a manifest. Preview the archive, select the sections to restore, then choose whether to merge or replace existing data. Only custom subscriptions are exported. Both restore modes preserve the device’s built-in subscription settings.

## Chrome compatibility

Download confirmation passed device tests on every build below. Main-frame MessagePort support is checked independently. Child frames fall back to CDP when direct delivery is unavailable. New compatibility work targets the latest stable Chrome release for Android. Older builds retain verified features. Beta and Dev are for development testing only.

| Full Chrome version | Direct iframe MessagePort delivery | Cross-process iframe script inheritance | Ad-blocking Page state restoration |
| --- | --- | --- | --- |
| `159.0.8154.112` | Supported | Supported | Supported |
| `159.0.8154.107` | Supported | Supported | Supported |
| `159.0.8154.80` | Supported | Supported | Supported |
| `159.0.8154.58` | Supported | Supported | Supported |
| `158.0.8127.125` | Disabled | Supported | Supported |
| `158.0.8127.107` | Disabled | Supported | Disabled |

**Compatibility is not guaranteed for unlisted builds, even if only the patch number differs.** chromix automatically locates Java entry points, cold-start tab restoration, download confirmation, direct iframe MessagePort delivery and cross-process iframe script inheritance. Download confirmation, direct delivery and script inheritance independently check the native library at runtime without a prelisted Chrome major version or Build ID. Locator caches are isolated by build. If inheritance checks fail, chromix falls back to regular CDP. For ad blocking, chromix verifies allocation and copying in the current library and identifies the Page field from changes in the same session when Page is enabled. If the field is ambiguous or validation fails, ordinary inheritance and asynchronous CDP remain available. Ad-blocking scriptlets in cross-process iframes may then run after the first page script.

On Android arm64, query parameter removal for HTTP requests was verified with dedicated Workers in Chrome `158.0.8127.107` and with both dedicated and shared Workers in `159.0.8154.112`. Neither build reports a CDP Fetch pause for WebSocket handshakes, so `$websocket` rules cannot apply during the handshake.

On Chrome `159.0.8154.112`, a same-origin popup that retains `window.opener` can run the opener’s registered main-world scriptlets before its first page script. Rules that depend on the destination document’s DOM or full URL may still miss that first script. If the opener’s CSP blocks inline scripts, the initial blank page may also block the scriptlet.

## Usage notes

- **Missing controls or problems after an update.** Check your full Chrome version and LSPosed scope, then force-stop and reopen Chrome. Open **Module settings** from the **chromix** app home screen (falls back to a built-in settings sheet if Chrome’s settings entry is unavailable) or go to **Settings → chromix → Module settings → Debug** to check **Hook status** and **Module log**. When reporting an issue, tap **Copy report** on the Hook status page.
- **Module and network request logs.** Open either page under **Module settings → Debugging**. Errors, warnings and important state changes appear by default. Turn on **Detailed diagnostics** for retry details. Network recording has its own switch. New request records last for the current Chrome process.
- **Reporting runtime issues.** Go to **Module log → ⋮ → Export diagnostic report**, preview and save the report, and include the time and steps when reporting the issue. The report covers the environment, hook status and module events. Network and script summaries are optional and off by default. For reproducible issues, enable detailed diagnostics before repeating the steps and export promptly.
- **Script log.** Choose **⋮ → Script log** in the userscript manager to view output and exceptions. Open it from a script’s details to see only that script. New records stay in memory by default. Check script output for private information before sharing.
- **Copy, export and clear.** Expand an entry to copy details or use **⋮** for bulk actions. You can export just the matching entries. Clearing includes entries hidden by filters. When opened from script details, clearing affects only that script.
- **Incognito mode.** Off by default. Enable ad blocking, userscripts, and external downloader in **Module settings → Incognito mode**; incognito block counts and module logs are not persisted.

## Userscript compatibility

- On Chrome `159.0.8154.107` and `159.0.8154.112`, new windows that retain `window.opener` can miss `document-start` userscript injection.
- GM storage is limited to **8 MiB** per script, including key names and encoded values.
- Request bodies for XHR and HTTP(S) downloads are limited to **16 MiB**. XHR responses are capped at **64 MiB** for HTTP(S) and **16 MiB** for decoded `data:` URLs.
- Userscript downloads automatically rename files to avoid conflicts. The `prompt` and `overwrite` options are unsupported.

## Building from source

The Android build requires JDK 21, the Android SDK, NDK 27.2.12479018, and the Rust Android arm64 target. Gradle packages the [GM runtime](app/src/main/resources/io/github/chromix/userscripts/gm.js) from the repository, so a regular Android build needs no Node.js installation.

```bash
rustup target add aarch64-linux-android
cargo test --locked --manifest-path adblock-rust/Cargo.toml
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
python3 tools/check_adblock_apk.py app/build/outputs/apk/debug/app-debug.apk
```

The [userscript project](userscripts/) keeps upstream Violentmonkey files separate from the Android adapters. After changing a GM build input, [regenerate and test the script](tools/TESTING.md#updating-the-gm-runtime) before building the APK. Run device regressions from your computer with [tools/test](tools/test). See [Userscript regression](tools/TESTING.md#userscript-regression) for the full set of checks.

## License

chromix is licensed under the [GNU General Public License v3.0 or later](LICENSE.txt). Third-party components and their licenses are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
