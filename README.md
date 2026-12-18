# chromix

**简体中文** | [English](README.en.md)

**让官方 Android Chrome 用上桌面级扩展体验的 LSPosed 模块。**

无需更换魔改浏览器，直接在原版 Google Chrome（`com.android.chrome`）中原生集成 **油猴用户脚本、Rust 广告拦截、外部下载器接管、原生网络隐私增强**。

**当前真机验证版本：Android Chrome 稳定版 `159.0.8154.107`（`arm64-v8a`）。** 其他版本见[适配说明](#chrome-版本适配)。

---

## 核心功能

### 1. 油猴用户脚本（Userscripts）
- **一键安装与管理**：浏览 Greasy Fork 等脚本站时直接拦截 `.user.js` 链接预览安装；支持本地导入、内置语法高亮编辑器、按站点开关与自定义排除规则。
- **脚本运行**：直接复用 [Violentmonkey 2.50.0 的 JS 源码](userscripts/vendor/violentmonkey/src/injected/web)，通过 Android 适配层提供常用 `GM_*` / `GM.*` API（数据存储、跨域请求、文件下载、剪贴板、通知、标签页、菜单、Cookie 等），支持 `document-start` / `document-body` / `document-end` / `document-idle`、页面和隔离环境以及同源和跨源 iframe。
- 用 `GM.setValue('key', undefined)` 清除设置后，`GM.getValue('key', 默认值)` 会返回默认值。批量写入和传统 `GM_*` 接口遵循相同规则。`null` 会作为值保存。批量写入按顺序更新当前页并通知监听器。若后续值无法序列化，本批不落盘，已更新的当前页值仍可见。
- `GM.xmlHttpRequest` 和 `GM.download` 在加载成功或出错时兑现或拒绝 Promise。取消和超时请使用 `onabort`、`ontimeout` 或 `onloadend`，此时 Promise 保持待定。`GM.xmlhttpRequest` 和 `GM_xmlhttpRequest` 返回带 `abort()` 的普通对象。
- 沙箱脚本可直接使用 `cloneInto`、`createObjectIn` 和 `exportFunction`。与 Chrome 版暴力猴一致，`cloneInto` 返回原引用。声明 `@grant none` 时不注入这三个函数。
- **默认行为**：省略 `@run-at` 时使用 `document-end`。如需保留原来的异步调度，请声明 `@run-at document-idle`。省略 `@inject-into` 时默认使用 `auto`，优先在页面环境运行，页面环境不可用时按条件回退到隔离环境。`@sandbox DOM` 选择隔离环境，显式 `@inject-into` 优先。
- **请求限制**：XHR 和 HTTP(S) 下载的请求正文上限为 16 MiB，表单按编码后的大小计算。正数 `timeout` 包含读取上传流的时间。暂不支持 `cookiePartition`，传入除 `null`、`undefined` 外的值会在发送前报错。只有脚本不依赖分区选择时才可省略该选项。
- **脚本下载**：`GM_download` 和 `GM.download` 的单文件上限为 256 MiB（含本地 Blob 和 File）。重名默认保留原文件并另存一份，支持 `uniquify`；`saveAs` 打开系统选择器，`prompt` 和 `overwrite` 不支持。
- **名称与依赖**：按界面语言显示脚本名称和描述，不改变脚本身份。相对的 `@require` 和 `@resource` 地址以保存的安装网址为准；没有安装网址时请使用绝对 HTTP(S) 地址或 `data:`。同名资源以最后一条声明为准。

### 2. 广告拦截

使用 adblock-rust 0.13.6 进行网络匹配、参数清理、文档 CSP 和静态元素隐藏。支持元素选择器和 Brave 主世界脚本资源，包括 `set-constant`、`json-prune` 和 `abort-on-property-read`。[资源范围与版本](adblock-rust/resources/brave/README.md)。升级到 Rust 版会清空旧引擎的订阅和下载缓存。

首次创建广告配置时按 Android 系统首选语言环境的地区选择内置订阅。所有地区默认选中 EasyList、AdGuard Mobile Ads 和 uBlock filters，中国大陆（CN）额外选中 AdGuard Chinese。EasyPrivacy 和 AdGuard Cookie Notices 可手动启用。广告拦截总开关默认关闭，内置订阅中仅 uBlock filters 受信任。「重置内置订阅」恢复本地区的默认列表和设置，并保留自定义订阅。备份只导出自定义订阅，合并和覆盖恢复都保留本机的内置订阅设置。

Chrome 158.0.8127.107（Android arm64）已验证专用 Worker 发起的 HTTP 请求可清理查询参数。该版本的 WebSocket 握手不会触发 CDP Fetch 暂停事件，模块无法在握手阶段执行 `$websocket` 规则。

### 3. Chrome 原生增强

在 Chrome 的 **⋮ → 设置 → 主页** 中设置主页地址，再到 **⋮ → 设置 → chromix → Chrome 设置** 按需开启以下选项。启动和点按「＋」共用 Chrome 的主页设置，无需在 chromix 里另填网址。

- **启动时打开主页**：Chrome 未运行时，从桌面图标启动会打开主页。若已关闭 Chrome 主页，则打开新标签页。从其他应用打开链接时仍访问原链接。
- **保留上次的标签页**：仅在开启「启动时打开主页」后生效。**默认不恢复上次的普通标签页**，但不会清除浏览记录。想在打开主页的同时保留原有标签页，请开启此项。
- **点按加号打开主页**：点按网址栏旁、标签页列表顶部或标签组内的「＋」，在新标签页中打开主页。此选项可单独开启，不影响无痕标签页。
- **仅显示手动快捷方式**默认关闭。开启后，新标签页隐藏自动推荐的网站和快捷方式旁的图钉，保留固定状态和 Chrome 的添加入口。关闭后恢复图钉。浏览记录和地址栏建议不受影响。

- **外部下载器接管**：拦截网页下载并转发给 ADM、1DM、Aria2 等第三方下载器，也可随时切回系统下载。
- **禁用 WebRTC / 禁用 QUIC**：直接通过 Chromium 原生配置生效（阻止 WebRTC 非代理 UDP 泄露真实 IP，覆盖普通与无痕标签页；禁用 HTTP/3 QUIC 强制回退 TCP），不依赖脚本注入。
- **原生界面融入**：所有入口直接嵌入 Chrome 设置、地址栏左侧网站控件与网页右上角 `⋮` 菜单，适配深浅色与 Material Design 3 风格。

### 4. 分区备份与恢复
- 将「用户脚本」「广告拦截」「Chrome 设置」打包导出为带清单的 ZIP 备份文件；恢复时支持先预览包内内容、按分区勾选，并自由选择**覆盖替换**或**合并导入**。

---

## 运行环境

| 项目 | 要求 |
| :--- | :--- |
| 目标浏览器 | Google Chrome 稳定版（`com.android.chrome`） |
| 设备架构 | `arm64-v8a` |
| 系统版本 | Android 9.0 及以上（`minSdk 28`） |
| Xposed 框架 | LSPosed（API 102） |

### Chrome 版本适配

只为 Android Chrome 最新稳定版新增适配。已验证的旧版保留现有支持，不再补做新功能。Beta 和 Dev 仅用于开发测试。

下表中的版本均已通过真机验证，支持冷启动标签页恢复、下载确认和跨进程 iframe 用户脚本继承。

| Chrome 完整版本 | 维护状态 | 跨进程 iframe 广告脚本的 Page 状态恢复 |
| :--- | :--- | :--- |
| `159.0.8154.107` | 当前适配 | 支持 |
| `159.0.8154.80` | 已验证 | 支持 |
| `159.0.8154.58` | 已验证 | 支持 |
| `158.0.8127.125` | 历史适配 | 支持 |
| `158.0.8127.107` | 历史适配 | 不启用 |

**未列出的版本不保证兼容，即使只有末位版本号不同。** chromix 会自动查找 Java 入口，但原生功能需逐项校验 Chrome 原生库的构建标识（Build ID）和内部结构。校验未通过时，仅对应功能回退或停用。例如，没有 Page 状态恢复时，跨进程 iframe 中的广告脚本可能晚于网页首段脚本执行。

---

## 快速上手

1. 前往 **Releases** 下载安装 APK（正式版或开发版 Pre-release）。
2. 打开 **LSPosed 管理器** → 启用 `chromix` → 作用域仅勾选 **Chrome（`com.android.chrome`）**。
3. 首次启用或更新模块 APK 后，强行停止并重新打开 Chrome 以加载模块。
4. 在 Chrome 中使用：
   - **全部设置与管理**：右上角 `⋮` → **设置** → **chromix**
   - **当前网页快捷控制**：点击地址栏左侧的**网站控件**图标（或右上角 `⋮` 菜单）→ **用户脚本** / **广告拦截**

---

## 使用提示

- **停用或卸载模块前**：如果你开启了「禁用 WebRTC」或「禁用 QUIC」，因为它们直接写入了 Chrome 原生配置，停用或卸载模块前请先在 **设置 → chromix → Chrome 设置** 中关闭对应开关以恢复默认。
- **无痕模式**：用户脚本与广告拦截默认仅在普通标签页生效；原生「禁用 WebRTC」「禁用 QUIC」对普通与无痕标签页同时有效。
- **排查问题**：Chrome 更新后如遇到入口异常，可在 **设置 → chromix → 调试** 中查看 **Hook 状态** 与 **模块日志**。

---

## 从源码构建

```bash
# Android 构建需要 JDK 21、Android SDK、NDK 27.2.12479018 和 Rust arm64 目标
rustup target add aarch64-linux-android
cargo test --locked --manifest-path adblock-rust/Cargo.toml
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
python3 tools/check_adblock_apk.py app/build/outputs/apk/debug/app-debug.apk
```

---

## 开源许可

本项目基于 [GNU General Public License v3.0 or later](LICENSE.txt) 开源。第三方组件及许可声明详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
