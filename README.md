# chromix

**简体中文** · [English](README.en.md)

chromix 是面向 Android 版 Google Chrome 的 LSPosed 模块，提供用户脚本、广告拦截、外部下载器接管以及主页、快捷方式和网络增强。

[Releases](https://github.com/sa-yuyu/chromix/releases) · [快速上手](#快速上手) · [Chrome 版本适配](#chrome-版本适配) · [脚本兼容性](#脚本兼容性) · [从源码构建](#从源码构建)

## 快速上手

环境要求：Android 9+（`arm64-v8a`）、LSPosed（API 102）、Google Chrome 稳定版（`com.android.chrome`）。当前最新已验收版本为 **`159.0.8154.112`**，安装前请核对[已验证版本](#chrome-版本适配)。

1. 从 [Releases](https://github.com/sa-yuyu/chromix/releases) 安装正式版或 Pre-release APK。
2. 在 **LSPosed 管理器**中启用 **chromix**，作用域仅勾选 **Chrome**（`com.android.chrome`）。
3. 首次启用或更新模块后，强行停止并重开 Chrome。
4. 在 **⋮ → 设置 → chromix** 管理全部功能；针对当前站点可点击地址栏左侧**网站控件**或右上角 **⋮**。

> **提示**：广告拦截默认关闭，使用前请在 chromix 的广告拦截设置中开启总开关。

## 核心功能

- **用户脚本**：支持打开 `.user.js` 链接预览安装、导入本地文件、内置高亮编辑器及按站点开关/排除。运行时复用 [Violentmonkey 2.50.0 源码](userscripts/vendor/violentmonkey/src/injected/web)，支持常用 GM 接口、页面/隔离环境及同源/跨源 iframe，限制见[脚本兼容性](#脚本兼容性)。
- **广告拦截**：基于 adblock-rust 0.13.6，支持请求过滤、去参、CSP、元素隐藏/选择器及 [Brave 脚本资源](adblock-rust/resources/brave/README.md)。默认按系统地区启用内置订阅（EasyList、AdGuard Mobile Ads、默认受信任的 uBlock filters，中国大陆额外启用 AdGuard Chinese；可手动启用 EasyPrivacy 与 AdGuard Cookie Notices）。
- **主页与新标签页**：先在 **⋮ → 设置 → 主页** 填写网址，再到 **chromix → 模块设置 → Chrome 设置** 配置：
  - **启动时打开主页** / **保留上次的标签页**（开启启动主页时默认不恢复旧普通标签页，可勾选保留）
  - **点按「＋」打开主页**（不影响无痕标签页）
  - **仅显示手动快捷方式**（隐藏推荐站点与图钉，默认关闭）
  - **多行快捷方式**（按屏宽自动换行，兼容构建支持超过 8 个；开关变更或 Chrome 更新后需重启生效，默认关闭）
- **下载与网络**：支持将网页下载转交给 ADM、1DM、Aria2 等外部下载器；支持「禁用 WebRTC」（限制未代理 UDP）与「禁用 QUIC」（回退 TCP），对普通和无痕标签页均生效。**停用或卸载模块前，请先关闭这两项以恢复 Chrome 默认配置。**
- **无痕模式**：默认关闭，可在 **模块设置 → 无痕模式** 按功能单独启用广告拦截、用户脚本或外部下载器；无痕下的拦截计数与模块日志不落盘。
- **备份与恢复**：支持将用户脚本、广告自定义规则及 Chrome 设置导出为 ZIP，恢复前可预览并按分区合并或覆盖（保留本机内置订阅设置）。

## Chrome 版本适配

以下 Android Chrome 稳定版（`arm64-v8a`）已通过真机验收：

- `159.0.8154.112`、`159.0.8154.107`、`159.0.8154.80`、`159.0.8154.58`
- `158.0.8127.125`、`158.0.8127.107`

新增适配仅面向最新稳定版，Beta/Dev 仅用于开发测试。**未列出版本不保证兼容（即使仅末位不同）。** chromix 在运行时自动定位原生入口（按构建隔离缓存），校验失败时自动回退常规 CDP。不支持拦截 WebSocket 握手阶段的 `$websocket` 规则。

## 故障排查与日志

- **入口缺失或更新异常**：核对 Chrome 版本与 LSPosed 作用域，强停并重开 Chrome；可通过 **chromix 应用首页 → 打开模块设置**（Chrome 设置异常时自动回退内置页）或 **设置 → chromix → 模块设置 → 调试** 查看 **Hook 状态** 与 **模块日志**。
- **反馈与诊断**：在 **模块日志 → ⋮ → 导出诊断报告** 导出环境、Hook 状态与事件，或在 Hook 状态页点击「复制报告」。网络请求日志（仅当前进程有效）和脚本日志（**用户脚本 → ⋮ → 脚本日志**）可按需开启，分享脚本日志前请检查隐私信息。

## 脚本兼容性

- 在 Chrome `159.0.8154.107` / `159.0.8154.112` 上，保留 `window.opener` 的新窗口可能错过用户脚本的 `document-start` 注入。
- 单脚本 GM 存储上限为 **8 MiB**（含键名和编码后的值）。
- XHR 与 HTTP(S) 下载请求正文上限为 **16 MiB**；XHR 响应上限为 HTTP(S) **64 MiB**、`data:` 解码后 **16 MiB**。
- 脚本下载遇到重名文件时自动重命名，暂不支持 `prompt` 和 `overwrite`。

## 从源码构建

需要 JDK 21、Android SDK、NDK 27.2.12479018 及 Rust arm64 目标。常规构建直接打包仓库中的 [GM 运行时](app/src/main/resources/io/github/chromix/userscripts/gm.js)，无需 Node.js。

```bash
rustup target add aarch64-linux-android
cargo test --locked --manifest-path adblock-rust/Cargo.toml
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
python3 tools/check_adblock_apk.py app/build/outputs/apk/debug/app-debug.apk
```

修改 [userscripts/](userscripts/) 构建输入后，按[构建与测试指南](tools/TESTING.md#updating-the-gm-runtime)重新生成脚本。真机回归由 [tools/test](tools/test) 驱动，完整范围见[脚本回归说明](tools/TESTING.md#userscript-regression)。

## 开源许可

基于 [GNU General Public License v3.0 or later](LICENSE.txt) 开源，第三方组件声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
