# Third-party notices

## Xposed service, editor and regular expressions

The APK includes the following libraries. Their license texts are available in
the licenses screen and under `app/src/main/assets/licenses/`.

| Library | License | Asset |
| --- | --- | --- |
| [libxposed Service 102.0.0](https://github.com/libxposed/service) | Apache-2.0 | libxposed-service.txt |
| [sora-editor 0.24.7](https://github.com/Rosemoe/sora-editor/tree/0.24.7) | LGPL-2.1 | sora-editor.txt |
| [AndroidX CameraX 1.4.2 and Activity 1.9.3](https://developer.android.com/jetpack/androidx) | Apache-2.0 | apache-2.0.txt |
| [ZXing Core 3.5.4](https://github.com/zxing/zxing) | Apache-2.0 | apache-2.0.txt |
| [RE2/J 1.8](https://github.com/google/re2j/tree/re2j-1.8) | BSD-3-Clause | re2j.txt |

The libxposed API is a compile-time dependency supplied by the host framework.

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

Chromix embeds Violentmonkey v2.50.0, commit
`f3f4e7f50e92f84e83076046171e042ecce6c4ff`. The original files and license
are in `userscripts/vendor/violentmonkey/`. The build bundles seven original
`src/injected/web` modules (gm-api, gm-api-wrapper, gm-values, requests, tabs,
notifications and util) and selected declarations from `src/common/util.js`.
The upstream safe-bind Babel plugin retains the Babel authors' MIT notice.
`userscripts/scripts/build.cjs` binds imports to Android adapters, uses captured
iterators and produces `app/src/main/resources/io/github/chromix/userscripts/gm.js`.

`userscripts/src/` contains Chromix adapters for the Android mailbox, stored value
confirmation, notification and tab ownership, DOM, downloads, cookies and networking.
The sandbox and injection runtime adapt upstream gm-global-wrapper, safe-globals,
preinject-prepare, logs and content-side resource handling. The browser integration,
native transport and Android permission checks are specific to Chromix.

Source: https://github.com/violentmonkey/violentmonkey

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
