<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" width="88" alt="chromix icon" />
  <h1>chromix</h1>
  <p>为 Android 版 Google Chrome 带来用户脚本、Rust 广告拦截与实用浏览器增强的 LSPosed 模块</p>
  <p>
    <a href="https://github.com/sa-yuyu/chromix/releases"><img src="https://img.shields.io/github/v/release/sa-yuyu/chromix?include_prereleases&style=flat-square&label=Release" alt="Release" /></a>
    <a href="https://github.com/sa-yuyu/chromix/releases"><img src="https://img.shields.io/github/downloads/sa-yuyu/chromix/total?style=flat-square&label=Downloads" alt="Downloads" /></a>
    <a href="https://github.com/sa-yuyu/chromix/actions/workflows/build.yml"><img src="https://img.shields.io/github/actions/workflow/status/sa-yuyu/chromix/build.yml?style=flat-square&label=CI" alt="CI" /></a>
    <img src="https://img.shields.io/badge/Android-9%2B%20(arm64--v8a)-3DDC84?style=flat-square" alt="Android 9+" />
    <img src="https://img.shields.io/badge/LSPosed-API%20102-6750A4?style=flat-square" alt="LSPosed API 102" />
    <a href="LICENSE.txt"><img src="https://img.shields.io/github/license/sa-yuyu/chromix?style=flat-square" alt="License" /></a>
  </p>
  <p>
    <strong>简体中文</strong> · <a href="README.en.md">English</a>
  </p>
  <p>
    <a href="https://github.com/sa-yuyu/chromix/releases">下载 APK</a> ·
    <a href="#快速开始">快速开始</a> ·
    <a href="#chrome-版本适配">Chrome 版本</a> ·
    <a href="https://github.com/sa-yuyu/chromix/issues">反馈问题</a>
  </p>
</div>

## 核心特性

- **用户脚本**：基于 [Violentmonkey 2.50.0](userscripts/vendor/violentmonkey/src/injected/web) 运行时，支持打开 `.user.js` 链接一键预览安装、本地导入、语法高亮编辑与按站点开关/排除，完整支持常用 GM 接口、页面/隔离环境及同源/跨源 iframe。
- **Rust 广告拦截**：内置 `adblock-rust` 引擎，支持网络请求过滤、移除追踪参数、CSP 注入、元素隐藏与手动选择器，并支持 [Brave Scriptlets](adblock-rust/resources/brave/README.md)；按地区自动配置内置订阅（EasyList、AdGuard Mobile Ads、默认受信任的 uBlock filters，中国大陆额外启用 AdGuard Chinese；支持自定义与手动订阅）。
- **主页与新标签页增强**：无缝融入 Chrome 设置，支持启动时打开主页（可选保留上次标签页）、点按「＋」打开主页、仅显示手动快捷方式以及多行快捷方式（兼容构建支持超过 8 个）。
- **网站控件** 在「模块设置 → Chrome 设置 → 工具栏与快捷入口 → 网站控件」中，可分别隐藏「关于此网站」和「历史访问」。两项默认不隐藏，重新打开网站控件后生效，不影响浏览记录。地址栏左侧的网站控件图标默认始终显示，修改该选项后需重启 Chrome。
- **底部工具栏与底部地址栏**：在手机上恢复 Chrome「设置 → 外观 → 工具栏」入口。两种底栏可分别启用标签管理面板和自定义菜单。两个菜单共用排序和隐藏项。底部固定显示退出、设置和收起。常用工具中的「设置」默认隐藏，可在菜单排序中单独开启。菜单内可直接展开当前网页的用户脚本和广告拦截，长列表随菜单滚动。常用工具每页最多显示 8 个，左右滑动可翻页。「编辑菜单」默认排在最后，可移动或隐藏。底部工具栏提供后退、前进和主页按钮，底部地址栏在新标签页也会显示，可开启「输入框置底」，让地址栏在输入时紧贴键盘上方。
- **扫一扫**：可将普通标签页地址栏和新标签页的 Google 镜头按钮替换为离线二维码扫描器，支持相机、手电筒和相册，确认后再打开链接。
- **自定义搜索引擎**：解锁 Chrome 原生搜索引擎与网站搜索管理（内置「＋ 添加搜索引擎」入口与默认引擎重置），支持地址栏图标下拉临时切换默认搜索引擎，并在网站搜索模式下保留原生入口图标。
- **外部下载器与网络控制**：可将网页下载转交 ADM、1DM、Aria2 等外部下载器；提供原生「禁用 WebRTC」（限制未代理 UDP）与「禁用 QUIC」（回退 TCP）。
- **隐私与无痕隔离**：完全本地运行、零遥测与数据上报；无痕模式默认关闭，可按广告拦截、用户脚本、外部下载器分别启用，无痕下的拦截计数与模块日志均不落盘。
- **备份与恢复**：一键导出用户脚本、自定义广告规则、自定义搜索引擎与 Chrome 设置为 ZIP，恢复前支持预览并按分区合并或覆盖。

## 快速开始

**环境要求**：Android 9+（`arm64-v8a`）、LSPosed（API 102）、Google Chrome 稳定版（`com.android.chrome`）。

1. 前往 [Releases](https://github.com/sa-yuyu/chromix/releases) 下载并安装 APK（日常推荐正式版，体验新特性可选 Pre-release）。
2. 在 **LSPosed 管理器** 中启用 **chromix**，作用域仅勾选 **Chrome**（`com.android.chrome`）。
3. 强行停止并重新打开 Chrome，随后在 **⋮ → 设置 → chromix** 管理全部功能；可在「工具栏与快捷入口」中分别开关 Chrome 原生菜单和网站控件中的「用户脚本」「广告拦截」入口。自定义菜单的入口在「菜单排序与隐藏」中单独设置。

> [!IMPORTANT]
> **广告拦截默认关闭**。首次使用请前往 **设置 → chromix → 模块设置** 打开广告过滤开关。

> [!WARNING]
> **停用或卸载模块前**，请先在 **模块设置 → Chrome 设置** 中关闭已启用的「禁用 WebRTC」和「禁用 QUIC」，以恢复 Chrome 原生默认网络配置。

## Chrome 版本适配

chromix 在运行时动态定位并校验 Java 与原生入口（按构建隔离缓存，校验失败时自动回退至常规 CDP），仅面向 Android Chrome 稳定版维护适配。

以下版本（`arm64-v8a`）已通过真机验收：

- `159.0.8154.112`、`159.0.8154.107`、`159.0.8154.80`、`159.0.8154.58`
- `158.0.8127.125`、`158.0.8127.107`

## 已知限制与常见问题

<details>
<summary><strong>脚本兼容性与已知限制</strong></summary>

- 在 Chrome `159.0.8154.107` / `159.0.8154.112` 上，保留 `window.opener` 的新窗口可能错过用户脚本的 `document-start` 注入。
- 单脚本 GM 存储上限为 **8 MiB**（含键名和编码后的值）。
- XHR 与 HTTP(S) 下载请求正文上限为 **16 MiB**；XHR 响应上限为 HTTP(S) **64 MiB**、`data:` 解码后 **16 MiB**。
- 脚本下载遇到同名文件时自动重命名，暂不支持 `prompt` 和 `overwrite`。
- 广告过滤暂不支持拦截 WebSocket 握手阶段的 `$websocket` 规则。

</details>

<details>
<summary><strong>找不到入口或更新后异常？如何导出诊断报告？</strong></summary>

- **更新后第一次打开可能较慢**。需要重新扫描 Chrome 时，chromix 会尝试让标签页恢复和外链打开等到扫描与入口安装结束，最多等 5 秒。等待期间会尝试显示 chromix 启动画面。超时后浏览器继续启动，扫描在后台继续。后续启动通常会复用缓存。
- **找不到入口时**，先等几秒再重新打开 **⋮**，查看是否有 **用户脚本** 和 **广告拦截**。模块设置在 **⋮ → 设置 → chromix**。如果从其他应用打开链接时看不到这些入口，请再从桌面图标打开 Chrome 检查。
- **入口仍然缺失时**，确认正在使用 Chrome 稳定版，且 LSPosed 已启用 chromix 并勾选 Chrome。强行停止 Chrome 后从桌面重新打开。也可以从 **chromix 应用首页 → 打开模块设置** 进入，Chrome 设置入口不可用时会打开内置设置页。
- **查看日志与反馈**：在 **模块设置 → 调试** 查看 **Hook 状态**、**模块日志** 与 **网络请求日志**（仅当前进程有效）；在用户脚本页点击 **⋮ → 脚本日志** 查看脚本输出。
- **提交 Issue**：在 **模块日志 → ⋮ → 导出诊断报告** 预览保存（或在 Hook 状态页点击「复制报告」），附带故障时间与复现步骤前往 [Issues](https://github.com/sa-yuyu/chromix/issues) 反馈；分享脚本日志前请检查隐私信息。

</details>

<details>
<summary><strong>从源码构建与回归测试</strong></summary>

需要 JDK 21、Android SDK、NDK 27.2.12479018 与 Rust `aarch64-linux-android` 目标。常规构建直接打包仓库中的 [GM 运行时](app/src/main/resources/io/github/chromix/userscripts/gm.js)，无需安装 Node.js。

```bash
rustup target add aarch64-linux-android
cargo test --locked --manifest-path adblock-rust/Cargo.toml
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
python3 tools/check_adblock_apk.py app/build/outputs/apk/debug/app-debug.apk
```

修改 [userscripts/](userscripts/) 构建输入后，请按 [GM 运行时更新指南](tools/TESTING.md#updating-the-gm-runtime) 重新生成脚本。真机回归由 [tools/test](tools/test) 驱动，完整范围见 [脚本回归说明](tools/TESTING.md#userscript-regression)。

</details>

## 致谢与开源许可

- 感谢 [Violentmonkey](https://github.com/violentmonkey/violentmonkey)、[Brave / adblock-rust](https://github.com/brave/adblock-rust) 与 [LSPosed](https://github.com/LSPosed/LSPosed) 等优秀开源项目。
- 本项目基于 [GNU General Public License v3.0 or later](LICENSE.txt) 开源，第三方组件及许可声明详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
