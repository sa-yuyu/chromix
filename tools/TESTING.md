# Chromix test runner

Run from the repository root with Python 3.10 or newer. Use JAVA_HOME or Java on PATH for Gradle, Cargo on PATH or in ~/.cargo/bin for Rust, and Node.js 22+ with built-in WebSocket for browser target observation. Use ADB, PATH, ANDROID_HOME or ANDROID_SDK_ROOT to select adb. CHROMIX_CACHE_DIR optionally selects the directory of cached native libraries.

Device commands use `tools/device_adb.py` to match exactly one `model:25060RK16C` entry in `adb devices -l`. It must be online (`device`). No serial or digest needs to be configured. Each command rechecks the list and uses `adb -s`. If the bound target changes during a regression, restart the run after reconnecting.

Run `python3 tools/test suite tabs` for the daily multi-tab matrix (no opener). Run `python3 tools/test check --tag opener` separately for retained and alternating opener navigation, popup scripts and GM continuity. Report both results: daily success does not cover opener. Explicit case IDs and the `window` comparison tag remain available. Stress and boundary runs keep their original mixed navigation.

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

## Scriptlet 跨进程首段对照（Debug 真机）

从项目根目录执行，使用已授权的 Root 测试机，Chrome 稳定版需启用模块及调试接收器。显式模式会先运行用户脚本 frames 组，再临时关闭用户脚本，避免它的调试等待改变过滤时序；退出时恢复原开关、启动参数和 APK。会强停 Chrome，不要在日用会话上运行。不要同时启动其他自测或操作浏览器。保留 --restore-release。

~~~sh
python3 tools/test func --oopif-mode plain --restore-release
python3 tools/test func --oopif-mode wait --restore-release
python3 tools/test func --oopif-mode async --restore-release
python3 tools/test func --oopif-mode restore --restore-release
~~~

| 模式 | 过滤侧行为 |
| --- | --- |
| plain | 常规 CDP，不发布该自测根的原生继承信息，不开单独等待连接 |
| wait | Debug 专用 iframe 等待，保留普通注册准备 |
| restore | 走正式 Page 恢复路径，不预注册测试域名，保留异步 Page.enable。要求 holds 为正、seeded 与 attached 相等、两层首段及加载后的次数正确。 |
| async | 对该自测根关闭 Page 恢复，保留原生继承，按请求异步准备，允许既有 400 ms 保护，不开等待连接。 |

自测入口仅用于 Debug。正式能力在 Debug 和 Release 共用，仅对已验证的稳定版 arm64 Chrome 159.0.8154.80 和实际注册了 Scriptlet 的广告子会话启用。仅有锚点、用户脚本和 Worker 不写入状态。检查原生诊断 `pageRestore`、`pageSeeded`、`pageSkipped` 和 `pageLastSkip`，计数为进程累计值。

构建时可用 `-PchromixPageRestore=false` 单独关闭恢复。使用 `ORG_GRADLE_PROJECT_chromixPageRestore=false python3 tools/test func --oopif-mode restore --restore-release` 做负对照时，恢复断言应失败；另核对 `fallback=disabled`、`seeded=0`、普通继承仍在且无额外暂停。之后去掉该参数重新构建。

原 --oopif 仍跑原有流程，不能替代隔离后的对照。报告在 build/reports/functional/：adblock-模式-时间.json 保存各项断言，oopif-模式-时间.json 保存两个独立目标是否同时存活、模式、附加和分离计数、暂停计数及页面首段和 load 计数。valid 仅表示样本条件符合，不是功能通过；以命令退出状态、目标证据和页面结果共同判定。pauses 是本进程经 CdpTargets 观察到的暂停事件，可能含其他标签，不是浏览器全局跟踪；无等待组非零即作废。holds 仅指子文档为准备 Scriptlet 进入保护等待的次数，不代表没有 Fetch 拦截。retries 是依次移除重建的 3 个外层框架，不是 3 次双层导航。
