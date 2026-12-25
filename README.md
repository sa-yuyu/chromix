# chromix

**简体中文** · [English](README.en.md)

chromix 是为 Android 版 Google Chrome 开发的 LSPosed 模块。你可以直接在 Chrome 里安装用户脚本、拦截广告、将下载交给外部下载器，还能自定义主页、快捷方式和网络设置。

[Releases](https://github.com/sa-yuyu/chromix/releases) · [快速上手](#快速上手) · [Chrome 版本适配](#chrome-版本适配) · [脚本兼容性](#脚本兼容性) · [从源码构建](#从源码构建)

## 快速上手

需要 Android 9 或更高版本（`arm64-v8a`）、LSPosed（API 102）和 Google Chrome 稳定版（`com.android.chrome`）。Chrome **`159.0.8154.112`** 已通过原生适配验收。安装前请核对[完整版本号](#chrome-版本适配)。

1. 从 [Releases](https://github.com/sa-yuyu/chromix/releases) 下载并安装 APK。日常使用选正式版，体验开发中的功能可选 Pre-release。
2. 在 **LSPosed 管理器**中启用 **chromix**，作用域只勾选 **Chrome**（`com.android.chrome`）。
3. 首次启用或更新模块后，强行停止 Chrome，再重新打开。
4. 打开 **⋮ → 设置 → chromix** 管理全部功能。要调整当前网站，点按地址栏左侧的**网站控件**或右上角 **⋮**，选择**用户脚本**或**广告拦截**。

**广告拦截默认关闭。** 需要过滤广告时，请在 chromix 的广告拦截设置中打开总开关。

## 核心功能

### 用户脚本

在 Greasy Fork 等脚本站点打开 `.user.js` 链接，即可预览并安装脚本。也可以导入本地文件，用内置编辑器查看语法高亮、修改脚本，并按站点启用脚本或添加排除规则。脚本名称和描述跟随界面语言，切换语言不影响脚本身份。

运行时复用 [Violentmonkey 2.50.0 的 JavaScript 源码](userscripts/vendor/violentmonkey/src/injected/web)，通过 Android 适配层提供存储、跨域请求、下载、剪贴板、通知、标签页、菜单和 Cookie 等常用 GM 接口。支持页面环境、隔离环境以及同源和跨源 iframe。脚本作者可查看[已知限制](#脚本兼容性)。

### 广告拦截

使用 adblock-rust 0.13.6 过滤网络请求、移除网址查询参数、应用文档内容安全策略（CSP）和隐藏页面元素。可用元素选择器手动隐藏内容。支持在页面主环境运行 [Brave 脚本资源](adblock-rust/resources/brave/README.md)，包括 `set-constant`、`json-prune` 和 `abort-on-property-read`。

首次配置时，chromix 按 Android 系统首选语言的地区选择内置订阅。

| 范围 | 订阅 |
| --- | --- |
| 所有地区默认选中 | EasyList、AdGuard Mobile Ads、uBlock filters |
| 中国大陆（CN）额外选中 | AdGuard Chinese |
| 可手动启用 | EasyPrivacy、AdGuard Cookie Notices |

内置订阅中仅 uBlock filters 默认受信任。「重置内置订阅」会恢复本地区的默认列表和设置，保留自定义订阅。从旧引擎升级到 Rust 引擎时，旧引擎的订阅和下载缓存会被清空。

### 主页和新标签页

先在 **⋮ → 设置 → 主页** 填写网址，再到 **⋮ → 设置 → chromix → 模块设置 → Chrome 设置** 选择打开方式。启动和点按「＋」共用 Chrome 的主页地址。

- **启动时打开主页**。Chrome 未运行时，点按桌面图标会打开主页。若已关闭 Chrome 主页，则打开新标签页。其他应用发来的链接仍会打开原网址。
- **保留上次的标签页**。开启「启动时打开主页」后，**默认不恢复上次的普通标签页**。要同时保留这些标签页，请开启此项。浏览记录不受影响。
- **点按加号打开主页**。点按地址栏旁、标签页列表顶部或标签组内的「＋」即可在新标签页打开主页。此项可独立启用，不影响无痕标签页。
- **仅显示手动快捷方式**。默认关闭。开启后，新标签页隐藏推荐网站和图钉，保留已固定的快捷方式和添加入口。关闭后恢复图钉。浏览记录和地址栏建议不受影响。
- **多行快捷方式**。默认关闭。在「设置 → chromix → 模块设置 → Chrome 设置 → 启动和新标签页」开启后，快捷方式按页面宽度自动换行。更改开关后重启 Chrome 生效。检测到 Chrome 支持扩容时，超过 8 个仍可继续添加。更新 Chrome 后首次启动会重新检测，可能需要再重启一次。关闭后恢复横滑，超出原生上限的项目需重新开启才能看到。添加、编辑、名称和图标沿用 Chrome。

### 下载与网络

网页下载可交给 ADM、1DM、Aria2 等外部下载器，也可随时切回系统下载。脚本发起的下载另有[重名处理规则](#脚本兼容性)。

「禁用 WebRTC」会限制 WebRTC 使用未经代理的 UDP，降低暴露本机 IP 的风险。「禁用 QUIC」会让 Chrome 回退到 TCP。两项设置直接写入 Chromium 原生配置，对普通和无痕标签页都生效。

**停用或卸载模块前**，请先到 **设置 → chromix → 模块设置 → Chrome 设置** 关闭已启用的「禁用 WebRTC」和「禁用 QUIC」，恢复 Chrome 默认配置。

### 备份与恢复

用户脚本、广告拦截和 Chrome 设置可导出为带清单的 ZIP 文件。恢复前可预览内容，勾选需要的分区，再选择合并或覆盖。广告订阅只导出自定义列表，两种恢复方式都会保留本机的内置订阅设置。

## Chrome 版本适配

以下版本均在 Android 真机上验证过下载确认。主框架的 MessagePort 传输独立检测，子框架无法直投时回退到 CDP。新增适配只面向 Android Chrome 最新稳定版。旧版保留已验证的功能，Beta 和 Dev 仅用于开发测试。

| Chrome 完整版本 | iframe MessagePort 直投 | 跨进程 iframe 脚本继承 | 广告 Page 状态恢复 |
| --- | --- | --- | --- |
| `159.0.8154.112` | 支持 | 支持 | 支持 |
| `159.0.8154.107` | 支持 | 支持 | 支持 |
| `159.0.8154.80` | 支持 | 支持 | 支持 |
| `159.0.8154.58` | 支持 | 支持 | 支持 |
| `158.0.8127.125` | 未启用 | 支持 | 支持 |
| `158.0.8127.107` | 未启用 | 支持 | 未启用 |

**未列出的版本不保证兼容，即使只有末位版本号不同。** chromix 自动定位 Java 入口、冷启动恢复、下载确认、iframe MessagePort 直投和跨进程 iframe 脚本继承。下载确认、直投和脚本继承分别校验当前原生库的结构，无需预先登记 Chrome 主版本或 Build ID。定位缓存按构建隔离。脚本继承校验失败时回退到常规 CDP。广告 Page 状态恢复会核验当前库的分配和复制逻辑，再从同一广告会话启用 Page 前后的状态变化识别字段。字段不唯一或校验失败时保留普通继承与异步 CDP，跨进程 iframe 中的广告脚本可能晚于网页首段脚本执行。

在 Android arm64 真机上，Chrome `158.0.8127.107` 的专用 Worker 和 `159.0.8154.112` 的专用及共享 Worker 均能按规则清理 HTTP 请求的查询参数。两个版本的 WebSocket 握手都不会触发 CDP Fetch 暂停事件，握手阶段无法执行 `$websocket` 规则。

在 Chrome `159.0.8154.112` 上，保留 `window.opener` 的同源弹窗可在页面首段脚本执行前应用父页已就绪的主世界 Scriptlet。依赖目标文档 DOM 或完整网址的规则仍可能错过首段。如果父页的 CSP 禁止内联脚本，初始空白页也可能拒绝执行这段 Scriptlet。

## 使用提示

- **找不到入口或更新后功能异常**。核对 Chrome 完整版本和 LSPosed 作用域，强行停止并重开 Chrome。可在 **chromix 应用首页 → 打开模块设置**（Chrome 设置入口异常时会自动回退到内置设置页）或 **设置 → chromix → 模块设置 → 调试** 查看 **Hook 状态** 和 **模块日志**；反馈问题时直接点 Hook 状态页的「复制报告」即可。
- **模块日志和网络请求日志**。在 **模块设置 → 调试** 中分别打开。默认记录错误、警告和重要状态变化。开启「详细诊断日志」可查看重试过程。网络请求需单独开启录制，新请求只在本次 Chrome 进程中保留。
- **反馈运行故障**。打开 **模块日志 → ⋮ → 导出诊断报告**，预览并保存，反馈时附上故障时间和操作步骤。报告包含运行环境、Hook 状态和模块事件。网络请求和脚本可选附加统计，默认关闭。若能复现，先开启详细诊断，再重复操作并尽快导出。
- **脚本日志**。在用户脚本管理页点 **⋮ → 脚本日志** 查看输出和异常，从脚本详情进入可限定到当前脚本。默认只在内存保留新记录。脚本输出可能包含私人信息，分享前请检查。
- **复制、导出与清空**。展开记录复制详情，或用各页的 **⋮** 菜单批量操作。筛选后可单独导出匹配结果。清空包含该页未显示的记录，从脚本详情进入时只清空该脚本。
- **无痕模式**。默认关闭。可在 **模块设置 → 无痕模式** 按需开启广告拦截、用户脚本和外部下载器；无痕下的拦截计数和模块日志不落盘。

## 脚本兼容性

- 在 Chrome `159.0.8154.107` 和 `159.0.8154.112` 上，保留 `window.opener` 的新窗口可能错过用户脚本的 `document-start` 注入。
- 每个脚本的 GM 存储上限为 **8 MiB**，包括键名和编码后的值。
- XHR 和 HTTP(S) 下载的请求正文上限为 **16 MiB**。XHR 的 HTTP(S) 响应上限为 **64 MiB**，`data:` 解码后上限为 **16 MiB**。
- 脚本下载遇到同名文件时自动重命名，暂不支持 `prompt` 和 `overwrite`。

## 从源码构建

Android 构建需要 JDK 21、Android SDK、NDK 27.2.12479018 和 Rust arm64 目标。Gradle 直接打包仓库中的 [GM 运行时](app/src/main/resources/io/github/chromix/userscripts/gm.js)，常规构建无需安装 Node.js。

```bash
rustup target add aarch64-linux-android
cargo test --locked --manifest-path adblock-rust/Cargo.toml
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
python3 tools/check_adblock_apk.py app/build/outputs/apk/debug/app-debug.apk
```

[用户脚本工程](userscripts/)将暴力猴原文件和 Android 适配代码分开维护。修改 GM 构建输入后，按[构建与测试指南](tools/TESTING.md#updating-the-gm-runtime)重新生成脚本，再构建 APK。真机回归由电脑端的 [tools/test](tools/test) 驱动，完整范围见[脚本回归说明](tools/TESTING.md#userscript-regression)。

## 开源许可

本项目基于 [GNU General Public License v3.0 or later](LICENSE.txt) 开源。第三方组件及许可声明详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
