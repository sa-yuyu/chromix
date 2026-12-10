# Third-party notices

## dexlib2 and Guava

`org.smali:dexlib2:2.5.2` reads the installed Chrome APK DEX files for host entry
point discovery. It is used as a library; its implementation is unmodified.
Source: https://github.com/JesusFreke/smali/tree/v2.5.2/dexlib2
The upstream BSD notices are bundled in `app/src/main/assets/licenses/dexlib2.txt`.
Its Guava dependency (including failureaccess) uses Apache License 2.0, bundled in
`app/src/main/assets/licenses/guava.txt`; source: https://github.com/google/guava.


## Public Suffix List

`app/src/main/resources/io/github/chromix/public_suffix_list.dat` is an unmodified
snapshot of the Mozilla Public Suffix List (ICANN and PRIVATE sections). It is used
to offer the registrable-domain exclusion shortcut without grouping unrelated sites.

Source: https://github.com/publicsuffix/list

Reference revision: `87a2c1b8de5886a133ff4da21b2aa6fec88d8739`.
License: Mozilla Public License 2.0, reproduced in
`app/src/main/assets/licenses/public-suffix-list.txt` and retained in the data header.
The independent Java matcher is specific to this project. Updating the snapshot
requires checking the upstream revision and rerunning `ScriptExclusionsTest`.

## Violentmonkey

Selected GM API behavior in `app/src/main/resources/io/github/chromix/userscripts.js`
is adapted with reference to Violentmonkey's implementation, including synchronous aliases,
DOM element thenables, menu identity, value listeners, resource URL caching,
tab handles, clipboard return values, notification controls, XHR body/event contracts,
inline resource selection, browser information accessors, zombie notification lifetime,
lazy XHR response/responseXML parsing, initialization error callbacks, option/callback snapshots,
non-finite numeric storage tags/no-op updates,
and GM_log serialization/buffering (web/logs.js and content/logs.js),
and GM_mcp registration/report/handler contracts (web/mcp.js and background/utils/mcp-execution.js).
The Android MCP registry, socket server and Python stdio relay are host-specific adaptations.
`sandbox-global.js` ports the Chromium global Proxy implementation from
`src/injected/web/gm-global-wrapper.js`, with host helpers and event handling adaptations.
`sandbox-safe.js` adapts native-reference capture from `web/safe-globals.js` and
`jsonDump` from `web/util.js`; private collections and DOM adapters are host-specific.
The script scope wrapper follows `background/utils/preinject-prepare.js`.
The explicit `window.close` / `window.focus` grant mapping follows
`web/gm-api-wrapper.js` and `background/utils/tabs.js`; its tab operations
are implemented by the Android host adapter.
The `violentmonkey/` runtime resource directory ports the selected gm-api.js tables,
gm-api-wrapper.js grant/context loop, gm-values.js listener/update logic, and
requests.js callback/response parsing, plus tabs.js and notifications.js handle/callback state.
`android-gm-browser.js` supplies native identities, operation acknowledgements, retry logic
and per-creation notification bridges to keep old handles separate from replacements.
`android-gm-download.js` uses the shared callback/Promise core extracted from
requests.js onRequestCreate for native file downloads. Download option normalization
and synchronous clipboard dispatch are ported from gm-api.js; Android output files,
clipboard conversion and completion callbacks retain host-specific behavior.
Local Blob/data URL resolution, bounded chunk transfer and native file verification
are Android adaptations; they do not port browser.downloads or the extension background.
Cookie dispatch ports gm-api.js gmCookieInvoker and the gm-api-wrapper.js method map.
The Android adapter android-gm-cookie.js retains authenticated native request identity,
serialization and callback error reporting; Cookie access and permissions still use CDP.
Their dependency boundary is
`android-gm-bridge.js`, which retains the module's storage encoding and transport,
and `android-gm-page.js`, which adapts DOM insertion, decoded resources and native menu rows.
The API core also ports resource cache buckets, menu identity/removal and DOM thenables
from gm-api.js; Android style IDs use per-script sequences.
Unmodified requests.js, gm-values.js, gm-api.js, tabs.js and notifications.js in `fixtures/violentmonkey/` are test-only
references under the same MIT license; their hashes and source revision are recorded there.
The LSPosed integration and native transport are specific to this project.

Source: https://github.com/violentmonkey/violentmonkey

Reference revision: `d53bb4a60055f0630d8c04ff42be97c7246743f1` (2.50.1).

The upstream license is reproduced below:

```text
MIT License

Copyright (c) 2017 Gerald

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```


## OkHttp, Okio, and Kotlin runtime

The module's HTTP transport uses OkHttp 4.12.0 (Square), which depends on Okio
and the Kotlin standard library (JetBrains). These libraries are distributed
under Apache License 2.0. License copies are bundled in
`app/src/main/assets/licenses/okhttp.txt`, `okio.txt`, and `kotlin.txt`.
Upstream copyright notices remain in the dependencies; no library source is modified.

- OkHttp: https://github.com/square/okhttp/tree/parent-4.12.0
- Okio: https://github.com/square/okio/tree/parent-3.6.0
- Kotlin: https://github.com/JetBrains/kotlin/tree/v1.8.21

OkHttp supplies HTTP methods including PATCH, cancellation, TLS, and streamed bodies.
The module implements its own bounded redirects, authorization checks, and per-request
Basic challenge handling. It does not use a browser Cookie jar or a global Authenticator.

## Android content filtering

The module uses Brave Software's adblock-rust 0.13.6 (MPL-2.0), JavaScript resources from brave/adblock-resources (MPL-2.0 with individual source notices), and scriptlet functions from Brave's fork of uBlock Origin (Copyright Raymond Hill and contributors, GPL-3.0-or-later). See the [pinned resource sources](adblock-rust/resources/brave/README.md) and the [Cargo lockfile](adblock-rust/Cargo.lock).
