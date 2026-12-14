# Chromix 与 Violentmonkey 兼容性对照表

核对日期：2026-12-13。Chromix 基线为 `dev` 工作区（HEAD `b304659`，[默认构建版本](app/build.gradle) `0.4.108` / `152`）。Violentmonkey（下称 VM）固定为 [d53bb4a60055f0630d8c04ff42be97c7246743f1](https://github.com/violentmonkey/violentmonkey/tree/d53bb4a60055f0630d8c04ff42be97c7246743f1)，[package.json](https://github.com/violentmonkey/violentmonkey/blob/d53bb4a60055f0630d8c04ff42be97c7246743f1/package.json) 标记 `2.50.1`、`beta: 1`。

这是**源码对照**，不是兼容率或真机验收报告。默认设置参考 VM [元数据文档](https://violentmonkey.github.io/api/metadata-block/)，接口参考 [GM 文档](https://violentmonkey.github.io/api/gm/)；返回类型和别名以固定提交的 [gm-api.js](https://github.com/violentmonkey/violentmonkey/blob/d53bb4a60055f0630d8c04ff42be97c7246743f1/src/injected/web/gm-api.js) 和 [gm-api-wrapper.js](https://github.com/violentmonkey/violentmonkey/blob/d53bb4a60055f0630d8c04ff42be97c7246743f1/src/injected/web/gm-api-wrapper.js) 为准。下表的「相同」只指该行描述的行为。

## 移植时先检查这几项

| 写法 | VM | Chromix | 建议 |
| --- | --- | --- | --- |
| 省略 `@inject-into` | 默认 `auto`，可由设置改变 | 通常为 `content`；声明 `@grant unsafeWindow` 时选 `page` | 需要页面对象时明确选 `page`；两种环境都可运行时可选 `auto`。 |
| 省略 `@run-at` | `document-end` | 同为 `document-end`，已安装脚本也适用 | 需要保留旧版的异步调度时，显式写 `@run-at document-idle`。 |
| 省略所有 `@grant` | 沙箱提供 `GM_info`、`GM.info` 和 `unsafeWindow` | 相同；声明其他 GM 权限的沙箱脚本也能使用 `unsafeWindow`，不额外授予 GM 权限 | `unsafeWindow` 指向当前执行环境的全局对象。`content` 中不能借此读取页面 JS 变量。 |
| `GM.xmlhttpRequest`（小写 h） | 通用名称映射，返回传统请求句柄 | 返回带 `abort()` 的 Promise | 两端都要 Promise 时用 `GM.xmlHttpRequest`（大写 H），并按此拼写声明 grant。 |
| `GM_mcp` / `GM.mcp` | 提供 MCP 接口 | **不支持**，已在 `1d38569` 移除 | 不要把脚本能启动当成该接口可用。 |

## 元数据和执行环境

| 项目 | VM 语义 | Chromix 实现与限制 |
| --- | --- | --- |
| `@match`、`@include`、`@exclude`、`@exclude-match` | 包含规则取并集，排除优先 | 相同优先级；安装要求至少一条 `@match` 或 `@include`。按 Web URL 匹配，不能假定全部正则语法及特殊协议等价。 |
| `@inject-into page` / `content` | 页面世界 / 隔离世界 | 支持两种显式选择。隔离环境共享 DOM，不等于能读取页面 JS 全局变量；`@grant none` 不会强制选择 `page`。 |
| `@inject-into auto` | 优先页面环境，不可注入时尝试隔离环境 | 在运行用户代码前决定是否回退，不因脚本自身报错重跑。回退时若已错过 `document-start` 或要求真实 `unsafeWindow`，会报错而非降级执行。 |
| `@run-at document-start` / `document-body` | 尽早执行 / 等待 `body` | 需要早期注册；错过注册会提示刷新。`body` 阶段等待节点出现，不能把 `document-end` 当作等价替代。 |
| `document-end` / `document-idle` | DOM 就绪时执行 / 之后异步执行 | DOM 仍在加载时监听 `DOMContentLoaded`；就绪后 `end` 直接执行，`idle` 再调度一次。晚注入无法恢复此前的事件顺序。 |
| iframe 和 `@noframes` | 默认可在匹配的子框架运行，声明后仅顶层 | 按框架 URL 匹配，处理同进程与跨进程目标。`@noframes` 禁用子框架执行。跨进程首段脚本时序需单独验收。 |
| `@grant` | 按名称授予接口，`none` 禁用沙箱包装 | 未知名称跳过，不自动授权；显式 `none` 不注入 `unsafeWindow`，与其他授权混用列为不支持。传统和现代名称应分别声明。 |
| `@name:语言`、`@description:语言` | 提供多语言名称与说明 | 展示时依次尝试完整语言标签、语言加地区、语言加文字系统、语言、原始字段。大小写不敏感，不用译名替换存储和更新所用的脚本身份。 |
| `@require` / `@resource` | 预载脚本依赖 / 命名资源 | 按顺序加载依赖；同名资源以最后一条声明为准，`GM_info.script.resources` 也只列出有效声明。支持 HTTP(S) 和内嵌 `data:`，相对地址限制见下文。 |
| `@antifeature`、`@compatible`、`@tag` | 脚本元数据 | 在 `GM_info.script` 中分别以数组提供，无声明时为空数组。保留本地化的名称和说明字段。识别声明不代表执行兼容性检查。 |
| `@top-level-await` / `@unwrap` | 可启用顶层 await 或选择不包装脚本 | 前者按声明启用异步包装，`await` 后续代码不保证仍处于原执行阶段；**不支持 `@unwrap`**。 |
| `GM_info` / `GM.info` | 运行环境、管理器与脚本信息 | `scriptHandler` 为 `chromix`。用 `GM_info.injectInto` 判断实际环境，`GM_info.script.injectInto` 是元数据声明，两者可能不同。 |

源码：[UserScript.java](app/src/main/java/io/github/chromix/script/UserScript.java)、[ScriptDependencies.java](app/src/main/java/io/github/chromix/script/ScriptDependencies.java)、[ScriptEarlyRuntime.java](app/src/main/java/io/github/chromix/script/ScriptEarlyRuntime.java)、[ScriptFrames.java](app/src/main/java/io/github/chromix/script/ScriptFrames.java)、[early-bootstrap.js](app/src/main/resources/io/github/chromix/early-bootstrap.js)、[userscripts.js](app/src/main/resources/io/github/chromix/userscripts.js)。上游参照 [inject.js](https://github.com/violentmonkey/violentmonkey/blob/d53bb4a60055f0630d8c04ff42be97c7246743f1/src/injected/content/inject.js)。

## GM 接口和返回值

下表按正常调用列出。除单独注明外，`foo` 代表传统 `GM_foo` 和现代 `GM.foo`。**现代接口不一定返回 Promise**；同步取得元素、句柄或 `undefined` 也不表示原生操作已经完成。

| 接口 | VM 返回值或行为 | Chromix 对照 |
| --- | --- | --- |
| `getValue`、`getValues`、`listValues` | 传统同步，现代 Promise | 相同。数组查询省略缺失键，默认值对象保留缺省值。无参 `getValues()` 读取全部是本模块扩展。 |
| `setValue`、`setValues`、`deleteValue`、`deleteValues` | 传统同步调用，现代 Promise | 相同调用形式。传统接口返回不代表已持久化；需要等待写入确认时用现代接口。 |
| `addValueChangeListener`、`removeValueChangeListener` | 两套均同步，注册返回监听 ID | 相同，支持本地和远端变化通知。 |
| `getResourceText` | 两套均同步 | 相同。未声明的资源返回 `undefined`。 |
| `GM_getResourceURL`、`GM.getResourceURL`、`GM.getResourceUrl` | 前两个同步，只有最后一个返回 Promise | 相同，另有同步的 `GM_getResourceUrl` 兼容拼写。资源类型见下表。 |
| `addElement`、`addStyle` | 同步返回带一次性 `then` 的元素 | 相同返回形式。未指定父节点时，`script`、`style`、`link`、`meta` 优先 `head`，再选 `body`、根节点；其他标签从 `body` 开始。不保证具备扩展的 CSP 处理能力。 |
| `registerMenuCommand`、`unregisterMenuCommand` | 同步注册和注销，默认以标题为 ID，同 ID 更新 | 按 ID 或完整标题注销；每脚本菜单表最多 50 项。原生面板回调传合成点击事件，不是真实的鼠标输入。 |
| `GM_xmlhttpRequest` / `GM.xmlHttpRequest` | 传统为请求句柄，现代为 Promise | 两者都带 `abort()`；小写 h 的现代拼写另见首表。 |
| `download` | 传统为下载句柄，现代为 Promise | 两者都带 `abort()`；文件名、保存位置及取消由 Android 处理。 |
| `GM_cookie` / `GM.cookie` | `list`、`set`、`delete` 分别使用回调或 Promise | 同样区分传统回调和现代 Promise；另有访问范围和授权检查。 |
| `openInTab` | 同步返回含 `close`、`closed`、`onclose` 的句柄 | 相同返回形式。`active`、`insert` 默认 `true`，另支持 `setParent`；不能假定支持所有桌面标签页选项。 |
| `notification` | 同步返回控制对象，`remove()` 返回 Promise | 相同返回形式。支持 `zombieUrl`、`zombieTimeout`；后者超过 24 小时会报错。 |
| `setClipboard`、`log` | 同步调用，不返回完成 Promise | 剪贴板限纯文本和 HTML；日志不提供 MCP 采集服务。 |
| `window.close`、`window.focus` | 可通过 grant 授予窗口操作 | 有原生处理路径，实际关闭、切换或前台显示取决于 Chrome 和 Android。 |
| `getTab`、`saveTab`、`getTabs`、`window.onurlchange` | 不在固定提交的上述 GM 接口和授权映射中 | **本模块扩展**，不作为 VM 通用能力。 |

源码：[接口分类及别名](app/src/main/resources/io/github/chromix/violentmonkey/gm-api.js)、[授权与异步绑定](app/src/main/resources/io/github/chromix/violentmonkey/gm-api-wrapper.js)、[值监听](app/src/main/resources/io/github/chromix/violentmonkey/gm-values.js)、[DOM 和菜单](app/src/main/resources/io/github/chromix/android-gm-page.js)、[标签页、通知和剪贴板](app/src/main/resources/io/github/chromix/android-gm-browser.js)、[原生分派](app/src/main/java/io/github/chromix/script/ScriptEngine.java)。

### 资源 URL 参数

[ScriptDependencies](app/src/main/java/io/github/chromix/script/ScriptDependencies.java) 使用保存的脚本安装网址解析相对引用，不使用当前标签页地址，也不因检查更新而切换到元数据更新网址。没有可用安装网址的本地脚本须使用绝对地址或 `data:`。脚本经过重定向时，保存的网址未必等于最终响应地址。`GM_info.script.resources` 保留声明地址，加载时再解析。依赖缓存格式升为 3，旧格式不能直接命中，需重新加载。加载失败不会把未完成的依赖当作可用结果。

两端按[资源声明地址](https://github.com/violentmonkey/violentmonkey/blob/d53bb4a60055f0630d8c04ff42be97c7246743f1/src/injected/web/gm-api.js#L236-L249)决定默认类型。下表是同步结果或 Promise 成功解析后的值。

| `@resource` 来源 | 省略第二个参数或传 `undefined` | `true` | `false` |
| --- | --- | --- | --- |
| 已缓存的 HTTP(S) 资源 | Blob URL | Blob URL | Data URL |
| 内嵌 `data:` 资源 | 原地址 | Blob URL | 原地址 |
| 未声明的名称 | `undefined` | `undefined` | `undefined` |

## Android 后端限制

| 项目 | Chromix 的具体行为 | 源码 |
| --- | --- | --- |
| 请求和重定向 | 原生网络层对目标执行 `@connect` 范围检查；通配符 `*` 不自动放行私网和回环目标。不能假定请求与页面 `fetch` 完全相同。 | [ScriptNetwork.java](app/src/main/java/io/github/chromix/script/ScriptNetwork.java) |
| 请求体和响应 | 有 `FormData`、二进制正文处理；响应支持文本、JSON、ArrayBuffer、Blob、Document。`responseType: 'stream'` 依赖可用的 `ReadableStream`，不代表上传也按流发送。 | [android-gm-bridge.js](app/src/main/resources/io/github/chromix/android-gm-bridge.js)、[ScriptTransfers.java](app/src/main/java/io/github/chromix/script/ScriptTransfers.java) |
| Cookie | 匿名网络请求与脚本直接调用 Cookie API 是不同路径。直接访问 HttpOnly Cookie 还要求全局和脚本级授权。 | [ScriptCookies.java](app/src/main/java/io/github/chromix/script/ScriptCookies.java)、[ScriptStore.java](app/src/main/java/io/github/chromix/script/ScriptStore.java) |
| 下载 | 支持 HTTP(S)、Blob/File、同源 `blob:` 和 `data:`；支持 `saveAs`。指定冲突策略时只接受 `uniquify`，不支持 `overwrite`、`prompt`。 | [android-gm-download.js](app/src/main/resources/io/github/chromix/android-gm-download.js)、[ScriptDownloadPicker.java](app/src/main/java/io/github/chromix/script/ScriptDownloadPicker.java) |

## 验证边界

[UserScriptTest](app/src/test/java/io/github/chromix/script/UserScriptTest.java) 覆盖默认阶段、显式覆盖和本地化回退；[ScriptDependencyResolutionTest](app/src/test/java/io/github/chromix/script/ScriptDependencyResolutionTest.java) 覆盖相对地址解析、同名资源、内嵌依赖顺序及旧缓存拒绝。[运行层测试](tools/test_userscripts_timing.mjs) 使用 Node 检查调度、授权、存储、监听、菜单和资源别名，另用桌面 Chrome 检查执行阶段与页面沙箱。严格 CSP 下的预编译路径和晚编译失败对照分别记录，不推断 Android 端行为。

目前没有与固定版 VM 逐接口实跑的完整差异报告。在线重定向与更新、Android 冷启动、跨进程嵌套 iframe、BFCache 恢复、下载落盘和系统通知仍需单独验收。
