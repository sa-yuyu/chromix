# 提案：内置 dsh-go-browse-use 浏览器桥接客户端

> 状态：WIP 草案（设计 + 代码草案，未完成）
> 关联：dsh-go-browse-use 0.1.x（引擎侧插件 1.14.1 / 浏览器扩展 1.15.0）

## 背景

dsh-go-browse-use 的浏览器端是一个 MV3 扩展：background service worker 向
`http://127.0.0.1:8790` 长轮询，执行 `tabs.list` / `page.text` / `page.snapshot` /
`page.click` 等命令。Android 版 Google Chrome 没有浏览器扩展子系统，chome 的
用户脚本运行时（Violentmonkey / GM_*）也拿不到 `chrome.tabs`、`chrome.scripting`、
`chrome.cookies`、`chrome.alarms` 这些扩展 API，因此无法在手机 Chrome 上加载这个扩展。

Chromix 是一个 Chrome 进程内的 LSPosed 模块，已有 CDP 通道（CdpClient）、Chrome
Java 对象桥（ChromeHost / ScriptBrowser）和 Activity 生命周期入口（ChromeUiHooks）。
可以不用扩展，直接在 Chromix 内实现一个和 dsh-go-browse-use 扩展等价的
「8780 桥接客户端」：对 dsh-go 的 bridge.cjs 冒充扩展的身份，对 Chrome 用 CDP 执行命令。

## 不做的事

不建议做「通用 Chrome 扩展加载器」：Android Chrome 的构建没有扩展系统（没有
chrome-extension:// scheme 处理，也没有扩展 service），只靠 LSPosed Java Hook
补不出完整的扩展运行时，代价和兼容风险都很大。内置一个 8790 协议客户端可以
覆盖 dsh-go-browse-use 的完整 `browser` 工具面，且不需要碰 Chrome 的扩展代码。

## 协议要点（来自 dsh-go-browse-use plugin/bridge/bridge.cjs）

- `GET /poll?sid=chromix-<id>&v=chromix-<ver>&n=Chromix`，带 `x-bb-token`，
  长轮询 25 秒，200 返回 `{id, cmd, args}`，204 空转继续。
- 执行完成 `POST /result` `{id, ok, data | error}`。
- 首次没有 token 时 `POST /pair` `{code:"", sid, auto:true}` 可自动配对（仅当
  TOKENS 为空时）；否则用 dsh-go 面板给的 6 位配对码 `POST /pair`。24h 到期用
  `POST /rotate` 换新 token。
- 桥接端 `authOk` 只在 `Origin` 存在且不是 `chrome-extension://`/`moz-extension://`
  时拒绝；HttpURLConnection 默认不发 Origin。为保险可显式设
  `Origin: chrome-extension://chromix`。
- 只连 127.0.0.1；不要把这个服务暴露到别的端口/网络。

## 建议实现结构

新增 `app/src/main/java/io/github/chromix/bridge/`：

- `BridgeService.java` — 进程内 daemon 线程：HttpURLConnection 长轮询、配对、
  token（SharedPreferences）、退避重连、分派命令；用 `ModuleLog` 记日志。
- `BridgeCommands.java` — `cmd` → 执行器映射（46 个 cmd 全表见
  dsh-go-browse-use extensions/dsh-go-browse-use-1.15.0-chromium.zip background.js
  `const CMDS = { ... }`）。
- `BridgeExecutor.java` — CDP 实现：
  - 标签：`ChromeHost.model(ChromeUiHooks.lastResumedActivity())` 的
    `TabModel.getCount()/getTabAt(i)`、`ChromeHost.tabId(tab)`、`tab.getTitle()` 等；
    或 `CdpClient.browser()` → `Target.getTargets`。
  - 页面：`CdpClient.browser()` → `Target.attachToTarget {flatten:true}` →
    `Runtime.evaluate {expression, awaitPromise:true, returnByValue:true}`；
    截图用 `Page.captureScreenshot`；导航 `Page.navigate` / `CdpClient.reloadTab`。
  - 复用现有 `ScriptEngine.evaluate`（private）或在同包新增页面求值入口；
    snapshot 可用注入的 JS 实现（原扩展的 fSnapshot 可照搬语义）。

启动点：`ChromixModule.initializeHost()` → `ChromeHostResolver.prepare(...)` 的
`resolvedStep(...)` 链里（ChromeHostResolver.ready() 之后），只在新增的
「dsh-go 浏览器桥接」开关打开时启动（默认关闭）。

## 命令覆盖

- 可直接由 CDP / ChromeHost 实现（多数）：ping、tabs.list、tab.get、tab.open、
  tab.close、tab.activate、tab.reload、page.info、page.text、page.html、page.links、
  page.query、page.snapshot、page.meta、page.mark、page.unmark、page.press、
  page.select、page.scrollTo、page.waitFor、page.dialog、page.help、page.observe、
  nav.back、nav.forward、nav.probe、nav.goto、page.eval、page.click、page.fill、
  page.scroll、page.wait、extract.emails、extract.phones、net.fetch、cookies.get、
  cookies.jar、screenshot、diag.log、diag.clear。
- 可降级/近似：page.bar、page.ring、tab.agent（原扩展的 UI 状态，不是功能必需）。
- 做不了：history.search、bookmarks.search（Chrome Android 无公开 API，可留
  「不支持」的明确错误）；tab.group（原扩展在 Android 本来就不支持）。

## 风险

- Chrome 进程被杀/后台冻结时轮询停止，和扩展被冻结是同一类问题。
- 需要主线程之外跑网络（NetworkOnMainThreadException）；读取超时要 >25s。
- 不要给网页可调；端口只绑 127.0.0.1，token 只存 Chrome 私有存储。


## WIP 实施进度（2026-12-26）

- `app/src/main/java/io/github/chromix/bridge/BrowserBridgeClient.java`：8790 协议客户端草案（长轮询/配对/result）。
- `app/src/main/java/io/github/chromix/bridge/BrowserBridgeExecutor.java`：CDP 执行器草案，46/46 命令名有分支；部分为简化实现。
- `ChromixModule.java`：`ChromeHostResolver.prepare` 的 resolvedStep 接 `BROWSER_BRIDGE` 开关。
- `ChromeSettingsPage.java` + `strings.xml`：Chrome 设置 → chromix 的开关（默认关）。
- 已通过 `./gradlew :app:compileDebugJavaWithJavac`；未做真机验证。
