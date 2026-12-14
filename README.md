# chromix

**简体中文** | [English](README.en.md)

**让官方 Android Chrome 用上桌面级扩展体验的 LSPosed 模块。**

无需更换魔改浏览器，直接在原版 Google Chrome（`com.android.chrome`）中原生集成 **油猴用户脚本、Rust 广告拦截、外部下载器接管、原生网络隐私增强**。

---

## 核心功能

### 1. 油猴用户脚本（Userscripts）
- **一键安装与管理**：浏览 Greasy Fork 等脚本站时直接拦截 `.user.js` 链接预览安装；支持本地导入、内置语法高亮编辑器、按站点开关与自定义排除规则。
- **脚本运行**：参考 Violentmonkey 语义实现常用 `GM_*` / `GM.*` API（数据存储、跨域请求、文件下载、剪贴板、通知、标签页、菜单、Cookie 等），支持 `document-start` / `document-body` / `document-end` / `document-idle`、页面和隔离环境以及同源和跨源 iframe。
- **默认行为**：省略 `@run-at` 时使用 `document-end`。如需保留原来的异步调度，请声明 `@run-at document-idle`。沙箱脚本可直接使用当前环境的 `unsafeWindow`，不会因此切换到页面环境。详见[兼容性对照表](VIOLENTMONKEY_COMPATIBILITY.md)。
- **名称与依赖**：按界面语言显示脚本名称和描述，不改变脚本身份。相对的 `@require` 和 `@resource` 地址以保存的安装网址为准；没有安装网址时请使用绝对 HTTP(S) 地址或 `data:`。同名资源以最后一条声明为准。

### 2. 广告拦截

使用 adblock-rust 0.13.6 进行网络匹配、参数清理、文档 CSP 和静态元素隐藏。支持元素选择器和 Brave 主世界脚本资源，包括 `set-constant`、`json-prune` 和 `abort-on-property-read`。[资源范围与版本](adblock-rust/resources/brave/README.md)。升级到 Rust 版会清空旧引擎的订阅和下载缓存。

首次创建广告配置时按 Android 系统首选语言环境的地区选择内置订阅。所有地区默认选中 EasyList、AdGuard Mobile Ads 和 uBlock filters，中国大陆（CN）额外选中 AdGuard Chinese。EasyPrivacy 和 AdGuard Cookie Notices 可手动启用。广告拦截总开关默认关闭，内置订阅中仅 uBlock filters 受信任。「重置内置订阅」恢复本地区的默认列表和设置，并保留自定义订阅。备份只导出自定义订阅，合并和覆盖恢复都保留本机的内置订阅设置。

Chrome 158.0.8127.107（Android arm64）已验证专用 Worker 发起的 HTTP 请求可清理查询参数。该版本的 WebSocket 握手不会触发 CDP Fetch 暂停事件，模块无法在握手阶段执行 `$websocket` 规则。

### 3. Chrome 原生增强
- **外部下载器接管**：拦截网页下载并转发给 ADM、1DM、Aria2 等第三方下载器，也可随时切回系统下载。
- **禁用 WebRTC / 禁用 QUIC**：直接通过 Chromium 原生配置生效（阻止 WebRTC 非代理 UDP 泄露真实 IP，覆盖普通与无痕标签页；禁用 HTTP/3 QUIC 强制回退 TCP），不依赖脚本注入。
- **原生界面融入**：所有入口直接嵌入 Chrome 设置、地址栏左侧网站控件与网页右上角 `⋮` 菜单，适配深浅色与 Material Design 3 风格。

### 4. 分区备份与恢复
- 将「用户脚本」「广告拦截」「Chrome 设置」打包导出为带清单的 ZIP 备份文件；恢复时支持先预览包内内容、按分区勾选，并自由选择**覆盖替换**或**合并导入**。

---

## 运行环境

| 项目 | 要求 |
| :--- | :--- |
| 目标浏览器 | Google Chrome（`com.android.chrome`） |
| 设备架构 | `arm64-v8a` |
| 系统版本 | Android 9.0 及以上（`minSdk 28`） |
| Xposed 框架 | LSPosed（API 102） |
| 最近验证版本 | Chrome `158.0.8127.107` |

> chromix 在首次启动时通过离线 DEX 结构自动解析 Chrome 内部入口，不依赖硬编码混淆名，Chrome 常规升级后通常可自动适配。

---

## 快速上手

1. 前往 **Releases** 下载安装 APK（正式版或开发版 Pre-release；开发版附带的 `debug` 包额外包含内置自动测试入口）。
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
