# chromix

**简体中文** · [English](README.en.md)

chromix 是为 Android 版 Google Chrome 开发的 LSPosed 模块。你可以直接在 Chrome 里安装用户脚本、拦截广告、将下载交给外部下载器，还能自定义主页、快捷方式和网络设置。

[Releases](https://github.com/sa-yuyu/chromix/releases) · [快速上手](#快速上手) · [Chrome 版本适配](#chrome-版本适配) · [脚本兼容性](#脚本兼容性) · [从源码构建](#从源码构建)

## 快速上手

需要 Android 9 或更高版本（`arm64-v8a`）、LSPosed（API 102）和 Google Chrome 稳定版（`com.android.chrome`）。当前适配并通过真机验证的 Chrome 版本为 **`159.0.8154.107`**。安装前请核对[完整版本号](#chrome-版本适配)。

1. 从 [Releases](https://github.com/sa-yuyu/chromix/releases) 下载并安装 APK。日常使用选正式版，体验开发中的功能可选 Pre-release。
2. 在 **LSPosed 管理器**中启用 **chromix**，作用域只勾选 **Chrome**（`com.android.chrome`）。
3. 首次启用或更新模块后，强行停止 Chrome，再重新打开。
4. 打开 **⋮ → 设置 → chromix** 管理全部功能。要调整当前网站，点按地址栏左侧的**网站控件**或右上角 **⋮**，选择**用户脚本**或**广告拦截**。

**广告拦截默认关闭。** 需要过滤广告时，请在 chromix 的广告拦截设置中打开总开关。

## 核心功能

### 用户脚本

在 Greasy Fork 等脚本站点打开 `.user.js` 链接，即可预览并安装脚本。也可以导入本地文件，用内置编辑器查看语法高亮、修改脚本，并按站点启用脚本或添加排除规则。脚本名称和描述跟随界面语言，切换语言不影响脚本身份。

运行时复用 [Violentmonkey 2.50.0 的 JavaScript 源码](userscripts/vendor/violentmonkey/src/injected/web)，通过 Android 适配层提供存储、跨域请求、下载、剪贴板、通知、标签页、菜单和 Cookie 等常用 GM 接口。支持页面环境、隔离环境以及同源和跨源 iframe。脚本作者可查看[执行时机和 API 限制](#脚本兼容性)。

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

先在 **⋮ → 设置 → 主页** 填写网址，再到 **⋮ → 设置 → chromix → Chrome 设置** 选择打开方式。启动和点按「＋」共用 Chrome 的主页地址。

- **启动时打开主页**。Chrome 未运行时，点按桌面图标会打开主页。若已关闭 Chrome 主页，则打开新标签页。其他应用发来的链接仍会打开原网址。
- **保留上次的标签页**。开启「启动时打开主页」后，**默认不恢复上次的普通标签页**。要同时保留这些标签页，请开启此项。浏览记录不受影响。
- **点按加号打开主页**。点按地址栏旁、标签页列表顶部或标签组内的「＋」即可在新标签页打开主页。此项可独立启用，不影响无痕标签页。
- **仅显示手动快捷方式**。默认关闭。开启后，新标签页隐藏推荐网站和图钉，保留已固定的快捷方式和添加入口。关闭后恢复图钉。浏览记录和地址栏建议不受影响。

### 下载与网络

网页下载可交给 ADM、1DM、Aria2 等外部下载器，也可随时切回系统下载。脚本发起的下载另有[文件大小与重名处理规则](#脚本兼容性)。

「禁用 WebRTC」会限制 WebRTC 使用未经代理的 UDP，降低暴露本机 IP 的风险。「禁用 QUIC」会让 Chrome 回退到 TCP。两项设置直接写入 Chromium 原生配置，对普通和无痕标签页都生效。

**停用或卸载模块前**，请先到 **设置 → chromix → Chrome 设置** 关闭已启用的「禁用 WebRTC」和「禁用 QUIC」，恢复 Chrome 默认配置。

### 备份与恢复

用户脚本、广告拦截和 Chrome 设置可导出为带清单的 ZIP 文件。恢复前可预览内容，勾选需要的分区，再选择合并或覆盖。广告订阅只导出自定义列表，两种恢复方式都会保留本机的内置订阅设置。

## Chrome 版本适配

以下版本均在 Android 真机上验证过冷启动标签页恢复、下载确认和跨进程 iframe 用户脚本继承。新增适配只面向 Android Chrome 最新稳定版。旧版保留已验证的功能，Beta 和 Dev 仅用于开发测试。

| Chrome 完整版本 | 维护状态 | 跨进程 iframe 广告脚本的 Page 状态恢复 |
| :--- | :--- | :--- |
| `159.0.8154.107` | 当前适配 | 支持 |
| `159.0.8154.80` | 已验证 | 支持 |
| `159.0.8154.58` | 已验证 | 支持 |
| `158.0.8127.125` | 历史适配 | 支持 |
| `158.0.8127.107` | 历史适配 | 不启用 |

**未列出的版本不保证兼容，即使只有末位版本号不同。** chromix 自动查找 Java 入口，并按功能校验 Chrome 原生库的 Build ID 和内部结构。校验失败时，对应功能会回退或停用。例如，未启用 Page 状态恢复时，跨进程 iframe 中的广告脚本可能晚于网页首段脚本执行。

在 Chrome `158.0.8127.107` 的 Android arm64 真机测试中，专用 Worker 的 HTTP 请求可以清理查询参数。该版本的 WebSocket 握手不会触发 CDP Fetch 暂停事件，因此握手阶段无法执行 `$websocket` 规则。

## 使用提示

- **找不到入口或更新后功能异常**。核对 Chrome 完整版本和 LSPosed 作用域，强行停止并重开 Chrome。可在 **设置 → chromix → 调试** 查看 **Hook 状态** 和 **模块日志**。
- **无痕模式**。用户脚本与广告拦截默认仅在普通标签页生效。
- **新窗口注入时机**。在 Chrome `159.0.8154.107` 上，保留 `opener` 的新窗口可能先执行网页的首段脚本，再运行 `document-start` 用户脚本。

## 脚本兼容性

<details>
<summary>执行时机、沙箱与依赖</summary>

- 支持 `document-start`、`document-body`、`document-end` 和 `document-idle`。省略 `@run-at` 时使用 `document-end`。需要异步调度时声明 `@run-at document-idle`。
- 默认注入方式为 `auto`，优先使用页面环境，在条件允许时回退到隔离环境。`@sandbox DOM` 选择隔离环境，显式 `@inject-into` 优先。
- 沙箱提供 `cloneInto`、`createObjectIn` 和 `exportFunction`。与 Chrome 版暴力猴一致，`cloneInto` 返回原引用。声明 `@grant none` 时不注入这三个函数。
- 相对的 `@require` 和 `@resource` 地址基于保存的安装网址解析。没有安装网址时，请使用绝对 HTTP(S) 地址或 `data:`。同名资源以最后一条声明为准。

</details>

<details>
<summary>存储、网络请求与下载</summary>

- `GM.setValue('key', undefined)` 清除值，之后 `GM.getValue('key', fallback)` 返回默认值。`null` 会作为值保存。批量写入和传统 `GM_*` 接口遵循相同规则。
- 批量写入按顺序更新当前页并通知监听器。若后续值无法序列化，本批不会写入数据库，当前页仍能读到之前已更新的值。
- `GM.xmlHttpRequest` 和 `GM.download` 的 Promise 在加载成功时兑现，出错时拒绝。取消或超时会让 Promise 保持待定，请使用 `onabort`、`ontimeout` 或 `onloadend`。小写 h 的 `GM.xmlhttpRequest` 和 `GM_xmlhttpRequest` 返回带 `abort()` 的普通对象。
- `GM.cookie.set` 和 `GM.cookie.delete` 成功时返回的 Promise 兑现为 `null`。`storeId` 可省略或填字符串 `"0"`，仅访问当前普通配置中脚本获准访问的 Cookie。
- 同一页面的 XHR 和下载共用 8 个活动名额，最多再排队 56 个请求。排队数据也有总量限制。正数 `timeout` 包含读取上传流和排队的时间。
- XHR 最多跟随 20 次重定向，HTTP(S) 下载最多跟随 5 次。传入没有任何字段的 `FormData` 会在请求发出前异步报错。字段值可以为空。
- XHR 支持本地读取 `data:` 地址，解码后的响应上限为 **16 MiB**。XHR 和 HTTP(S) 下载的请求正文上限为 **16 MiB**，表单按编码后的大小计算。与暴力猴一样，`cookiePartition`、`cookie`、`fetch`、`synchronous`、`redirect`、`nocache` 和 `revalidate` 会被忽略，不能用它们切换 Cookie 分区或禁止重定向。
- `GM_download` 和 `GM.download` 的单文件上限为 **256 MiB**，包括本地 Blob 和 File。默认的 `uniquify` 保留原文件并另存一份。`saveAs` 打开系统选择器。暂不支持 `prompt` 和 `overwrite`。HTTP(S) 下载成功后返回传输信息，`response` 为 `null`。

</details>

## 从源码构建

Android 构建需要 JDK 21、Android SDK、NDK 27.2.12479018 和 Rust arm64 目标。Gradle 直接打包仓库中的 [GM 运行时](app/src/main/resources/io/github/chromix/userscripts/gm.js)，常规构建无需安装 Node.js。

```bash
rustup target add aarch64-linux-android
cargo test --locked --manifest-path adblock-rust/Cargo.toml
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
python3 tools/check_adblock_apk.py app/build/outputs/apk/debug/app-debug.apk
```

[用户脚本工程](userscripts/)将暴力猴原文件和 Android 适配代码分开维护。修改 GM 运行时后，按[构建与测试指南](tools/TESTING.md#updating-the-gm-runtime)重新生成脚本，再构建 APK。真机回归由电脑端的 [tools/test](tools/test) 驱动。

## 开源许可

本项目基于 [GNU General Public License v3.0 or later](LICENSE.txt) 开源。第三方组件及许可声明详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
