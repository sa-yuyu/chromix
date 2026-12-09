# Android 广告过滤接入

2026-11-23，模块 0.4.3。在网络过滤、元素隐藏/手动标记和过程式过滤基础上，接入 uBO `removeparam` 及 8 种内置重定向资源。完成 Java 编译、JS 语法/产物检查和 Android Lint（0 错误、18 警告）；**未运行测试、未生成或安装新 APK、未操作手机**。原有 47 项独立核心/桌面测试不代表本次 Android 接入通过。

## 接口评估与选择

page `Fetch.enable` / `requestPaused` / `failRequest` / `continueRequest` 可以承担普通请求过滤，协议按能力连接，不匹配 Chrome 版本号。先复用已有本地 abstract socket 发现与 PID/UID 认证；不增加端口、root 或设备操作。

规则在 AndroidX JavaScriptEngine 1.0.0 提供的 **System WebView JavaScriptSandbox** 内运行，不依赖被暂停请求所属网页。仅使用独立 V8 isolate，没有 DOM、浏览器 Cookie 或页面可调用的绑定。启动探测 Promise 返回、大消息、isolate 终止和堆限制能力；缺失时显示原因并放行。该依赖增加的是独立服务执行环境，不是在 Chrome 进程创建 WebView。设备的 WebView 服务绑定和性能仍需真机确认。

`android/entry.js` 打包现有 uBO 核心；core-js 提供 WHATWG URL，fast-text-encoding 提供 UTF-8；会话 ID 由 Java UUID 生成，uBO 维护定时任务由原生周期驱动。没有伪造通用网络、Web Crypto 或浏览器扩展 API。订阅下载、缓存和日志由 Java 适配。

## 已接入的边界

- **请求**：每个普通标签页一个广告专属 CDP 连接，使用同一个传输类；用户脚本与广告分别持有连接、域和关闭权。读取线程只派发事件/响应，命令写入单独排队，事件线程不等待 CDP 返回。未开启 browser 全局 Fetch 或子目标自动附加。
- **上下文**：初始化 frame 树，跟踪附加/导航/移除及 loader；重定向每跳重新匹配。主页面请求放行，等待专用严格阻断提示页。未知、opaque、继承来源、远程 frame、未知类型及导航过渡按放行处理，不拿资源域名充当来源站点。
- **失败释放**：每个请求最多一次动作，匹配限时 1.2 秒，动作确认限时 1.5 秒；匹配失败先放行，协议错误/断线关闭本模块广告连接。待决请求、事件队列与全局引擎队列有上限；引擎失效停用过滤并显示重试状态。日志只有收到动作确认才标记 blocked/allowed/rewritten/substituted，未确认记 unknown。
- **规则更新**：候选 isolate 独立编译，旧 isolate 继续匹配；整批成功后事务保存缓存并替换引擎。失败保留上一版，引擎首次不可用则不启用 Fetch。配置保存与生效状态分开显示。新站点例外和关闭开关立即阻止新的取消动作，已发出的动作无法撤回。
- **订阅**：可添加、编辑、删除、启停及手动更新；0.4.13 起移除更新检查和定时更新。列表显示本地上次成功更新日期，单个或全部更新直接下载并重新编译，成功后才保存缓存和日期（HTTP 304 也刷新日期）。失败保留原规则和日期。冷启动优先加载缓存，启用但没有缓存的订阅仍会首次下载。HTTP 不携带浏览器 Cookie，最多五跳且拒绝 HTTPS 降级，20 秒覆盖整个下载链，UTF-8 严格解码，拒绝空响应/HTML。单份 32 MiB、总缓存 128 MiB；SQLite 以 1 MiB 块读取正文以避开 CursorWindow 限制。
- **设置与备份**：Chrome 广告设置提供总开关、状态/诊断、订阅、自定义规则、精确主机例外和可关闭的内存日志。沿用版本 1 广告配置与完整备份格式；`chrome-adblock-cache.db` 可重建、不备份，全量请求日志最多 500 条且默认关闭。当前页面另外持有独立内存记录（最多 500 条、约 2 MiB 文本），主文档或同文档 URL 变化时清空，CDP loader 标识区分同 URL 刷新，旧文档迟到的确认不写入新页面。累计拦截数另存于 `chrome_adblock_stats.db`，后台原子增量写入；JSON/ZIP 备份与恢复不访问此库。页面记录不读取或修改全局日志；订阅标题和原始规则在匹配时随结果返回。没有偷偷添加默认订阅。

首次发现标签页时初始请求可能已经发送，连接后刷新才能观察完整的新导航。隐身页及模块自动测试页不连接生产过滤会话；0.4.62 的广告诊断另有仅作用于本轮本机地址的测试会话。关闭用户脚本不影响广告开关，关闭广告只释放自己的会话。JS 堆设为每 isolate 192 MiB，更新时最多并存新旧两份；大列表内存和逐请求 Binder/CDP 往返延迟尚未测量。

## 元素隐藏与手动标记（0.4.1）

- **页面执行**：广告专属连接注册随机命名的隔离世界和 `Runtime.addBinding(executionContextName)`，新文档预注册，已打开文档通过 `Page.createIsolatedWorld` 补入。仅接收该世界的执行上下文；调用使用 `uniqueContextId`，每文档分配独立身份。URL、顶层站点、frame、loader 均由原生会话读取，网页不能自报来源或请求保存任意配置。
- **规则应用**：复用 `CosmeticRuntime`、uBO 通用 hash 扫描和外观查询，覆盖声明式站点/实体/通用规则、例外与原生 `:has()`。原生保存 CSS 计划并返回一次查询的票据，页面只能要求应用该计划。每文档串行替换/清空自己的 inspector 样式表；两次 `CSS.createStyleSheet(force:true)` 必须返回不同 ID，防止不支持该参数的后端复用共享表。正式规则和预览各占一张，不删除其他样式。
- **生命周期**：完整导航、frame 移除、配置/引擎替换、关闭时撤销查询和预览；同文档导航重新查询。正常关闭先释放 Fetch，再等待清空样式、销毁执行器和移除注册。断线时页面通过心跳超时停止扫描和标记；**已断开的协议无法确认 inspector 样式清理，可能需要刷新页面**。BFCache、后台冻结和进程切换仍需真实浏览器验证。
- **页面操作**：三点菜单新增“广告拦截”，显示运行状态、本站开关、设置入口和“手动标记元素”。标记面板是 Chrome 主题的原生控件，允许点击面板外网页，提供重选、父级、选择器编辑、预览、保存与取消；当前只选择顶层文档，iframe 元素可整体选择，不能进入其内部。
- **保存**：只能由原生“保存规则”授予一次保存资格。页面先验证选择器及匹配区域，宿主再经 uBO AST 校验，生成 `host##selector`，作用于主机及其子域。保存时在 SQLite 事务中读取并比对完整最新配置，确认文档和取消状态，才写入 `customRules`；配置冲突提示重试。界面关闭立即撤销资格；已提交的磁盘写入不会被取消回滚。规则随模块完整备份保存，在广告设置的“自定义规则”可编辑/删除。保存确认表示配置已落盘，新引擎加载结果另见运行状态。

页面每次查询限时 5 秒、最多 8 个待决操作；单页连接最多 128 个文档，扫描仍保留 20000 hash/100000 个后代的原有限额。样式计划超过 4 Mi 字符会拒绝，独立引擎返回上限 8 MiB；截断/拒绝不代表已经完整隐藏。状态中的“样式已应用”只代表协议确认，不统计隐藏元素，也不计入网络阻断数量。

## 过程式规则（0.4.2）

复用 uBO PSelector 算法，支持按文本、属性、样式、路径、父节点、嵌套条件等选择元素，以及隐藏、样式、移除节点/属性/class；[完整算子和限额](page/README.md#过程式元素过滤042)见页面说明。核心仍在独立 sandbox 编译，仅将当前文档的计划交给命名隔离世界执行。样式与执行计划共享版本标记，规则例外、站点暂停及过期返回校验共用原通道。

新增文本/属性变化观察、分批调度、选择器预算、异常隔离与暂停/销毁清理。页面心跳上报规则数、超限跳过及错误；移除操作显示刷新恢复提示。只统计应用规则，未把它计入网络拦截数。编译缓存格式升级为 3，用户配置及备份格式不变。新增回归用例只做语法检查，本轮没有运行 Node、桌面 Chrome 或设备测试。

## 参数清理与重定向资源（0.4.3）

规则匹配直接调用固定版本 uBO 的 `filterQuery` / `redirectRequest`，沿用参数名、正则/反选、例外、important、badfilter、资源别名与优先级语义。适配器只对 HTTP/HTTPS 的 GET/HEAD 子资源或子文档执行修饰，不改主页面导航、POST 或 WebSocket；全局关闭和站点暂停仍优先。

- **参数清理**：通过 `Fetch.continueRequest` 的 URL 覆盖删除查询参数，不另行下载、不转发请求头/正文。保留剩余参数顺序、重复项和编码，空值按上游序列化为无 `=` 的键。CDP 覆盖不会产生新暂停事件，因此核心对每次缩短后的 URL 重新匹配，最多清理 8 次，达到上限放行原请求并记录原因。原生端再次校验目标只减少查询项，不能改变协议、主机、路径、fragment 或添加/修改参数。
- **资源替代**：`redirect` 包含阻断，`redirect-rule` 只有在其他规则判定阻断时才选择资源，`none` 和对应例外可取消替代。仅打包 `noop.js`、`noop.css`、`noop.json`、`noop.txt`、`1x1.gif`、`2x2.png`、`3x2.png`、`32x32.png`，含上游别名；Java 校验类型后用 `Fetch.fulfillRequest` 返回 APK 内的原件，HEAD 不返回正文。响应设置准确 MIME、长度和 no-store；CORS 仅回显浏览器请求中有效的 Origin。
- **诊断与日志**：未打包的资源整条规则跳过并报告 `unsupported-resource`，不会降为普通阻断。已知资源遇到不适用的方法/类型则保留原阻断，并记录 `modifierStatus`。日志区分建议动作与 Chrome 确认结果，记录清理后的 URL、资源名及修饰规则来源；协议确认不代表资源已被页面接受或执行。

[资源清单](core/redirect-selection.json)与原件摘要固定在同一 uBO 提交，JS/Java 共用生成目录数据，不允许规则提供任意响应正文。编译产物格式升为 4；旧产物从原文重建，配置及备份格式不变。已写入核心、裸 V8、日志和 Android 命令构造用例，但未运行；浏览器 CORS/CSP/SRI、缓存、重定向链及实际请求内容仍待验证。

## 尚未接入或验证

0.4.64 接入顶层网页普通 scriptlet，范围见下节。完整重定向资源库、任意 URL/响应头/响应正文改写尚未接入；过程式 `shadow/content` 尚未支持。WebSocket、worker、OOPIF、缓存、BFCache、预渲染不在本批覆盖承诺内。生产会话不向隐身页、内部页、opaque/about:blank 来源和模块测试页注入；广告诊断会话仅允许自己的随机本机路径。可路由的普通同进程 frame 按独立文档处理，跨进程 frame 未自动附加。

Inspector CSS 能力依据此前桌面实验，Android 尚未验收；它不是 user-origin CSS，仍不能压过页面内联 `!important`。手动标记的触摸、键盘/底部面板、严苛 CSP 下高亮、页面已有事件监听器及无障碍操作也未做真机验证。

命名隔离世界与独立 inspector CSS 已写入本次宿主适配；后续 `WebDocument::InsertStyleSheet(kUser)` 用于真正用户级样式，`URLLoaderThrottle::Delegate` 和 `WebSocketConnectorImpl::Connect` 用于网络补充。原生 ABI、线程和二进制位置还不能拿现有静态候选当成已验证实现。

## 重建与待运行检查

提交中包含可直接由 Gradle 打包的 JS 产物，普通 Android 构建不需要 Node。修改核心后重建：

```sh
npm ci --ignore-scripts --prefix adblock
npm run bundle-android --prefix adblock
./gradlew :app:compileDebugJavaWithJavac :app:lintDebug
```

`bundle.json` 记录 uBO 提交、依赖版本、独立引擎、页面包及重定向资源 JSON 各自的 SHA-256 和字节数。裸 V8 bundle、Android frame 上下文、大订阅缓存事务及请求动作构造用例，本轮只做语法/编译检查，未运行。独立运行命令为 `node --test tools/tests/test_adblock_bundle.mjs`；Android 用例需要显式安装设备测试 APK 后运行。后续必须核对受控服务器实际收到的请求、同/跨源 iframe、重定向、断线/超时、配置变化和用户脚本共存，不能只看“已连接”或日志来验收。

0.4.1 后续验证应增加：命名世界绑定对主世界不可见、已有/新建 frame、动态 class/id、CSP、独立 inspector 表不互删、本站暂停/总开关清理、配置及引擎替换拒绝旧计划、预览/取消/导航/重选、保存冲突与取消、备份恢复、断线残留及 BFCache。当前没有运行这些用例，不以编译或 Lint 代替效果验收。


## 0.4.61：订阅子列表完整性

候选 JavaScriptSandbox 在下载前创建，共用固定 uBO 的条件预处理器；Java 只负责 HTTP、递归调度和 SQLite 缓存，避免两套条件判断。主列表与活动子列表分别保存原文及验证头，手动更新父列表收到 304 时仍检查子列表。编译全部成功后统一提交并替换引擎，失败保留旧规则与日期。冷启动从完整缓存恢复，无定时更新。

include 仅允许父列表最终地址所在目录内的相对路径；子列表重定向每跳检查同源及目录范围，不允许通过编码绕过相对路径检查。每个订阅最多 64 个文件、8 层嵌套，缓存最多 512 个文件；单文件 32 MiB、合计 128 MiB 继续适用。循环、缺失、超限与下载失败均拒绝本次候选。顶层订阅仍保留原有最多五次重定向及禁止 HTTPS 降级的策略。

当前页拦截详情显示所属订阅、子列表地址与原始行号；相同规则在不同子列表的同一行出现时，各来源都保留。缓存编译格式升为 5，配置和备份格式不变。原生 AdGuard `$app=` 不进入网络编译，诊断提示使用官方 uBO 版本。Scriptlet、额外替代资源及请求通道扩展仍未包含在本轮中。


## 0.4.62：模块内广告自动测试

入口为“模块设置 → 自动测试 → 广告拦截 → 运行全部测试”。用户脚本测试保留为同级入口。测试先使用生产下载器、SQLite 和规则引擎检查订阅，再打开本机专用标签页，由生产 Fetch/元素隐藏会话执行网页用例。测试网页需保持前台，完成后返回结果页复制报告。

15 个检查项目覆盖条件 include、来源行号、父 304/子更新、503/HTML 回退、循环/路径/重定向/深度拒绝、离线缓存恢复、规则/站点例外、Chrome 连接、正常放行/拦截、参数清理、替代资源、静态/动态/过程式元素隐藏、计数/来源和清理。另列 1 组未覆盖内容；真实服务器和网站、早期导航、iframe/worker/WebSocket、scriptlet 等不因内置测试通过而视为已验证。

每轮使用随机 loopback 路径、独立临时数据库和内存计数/日志，不接触用户配置及持久化统计；普通用户脚本和生产过滤跳过该测试地址。网页结果经 CDP 读取并与 HTTP 收到的请求交叉核对，超时不算成功拦截。测试共享进程唯一的 JavaScriptSandbox 连接，但拥有独立 isolate；借用期间生产开关关闭不会释放测试连接。停止、结束和卸载模块实例均清理临时资源，清理未确认单独报告失败。

用户已回传 2026-11-24 22:28:25 的真机结果：模块 0.4.62 / Chrome 158.0.8127.42，15 项通过、0 项失败、1 组未覆盖。


## 0.4.64：普通 scriptlet 与广告运行入口状态

采用固定 uBO 提交的资源函数、别名/依赖和 `make-scriptlets.js` + 三份执行模板；64 个普通资源可编译，trusted 资源与缺失资源明确诊断跳过。域名/子域、实体、正则/路径和精确/无参数例外沿用模板匹配；否定域名形式的例外目前拒绝并诊断。编译缓存格式升为 6，用户配置和备份不变。

Android 通过广告专属 CDP 连接分别注册 MAIN 与命名 ISOLATED 世界，连接完成后的新顶层 HTTP(S) 文档早期执行；不补跑当前文档，不暂停 iframe，不注入子框架/worker。首次打开页面可能已错过时机，连接后刷新生效。脚本总开关与广告开关相互独立。广告关闭、站点暂停或规则替换会移除/更新后续注册；已经修改的函数、Cookie、存储或 DOM 不能通用撤销，需刷新，持久化存储可能仍保留。没有授权 scriptlet 调用原生桥。

Hook 状态页在“广告拦截运行入口”分组显示生产引擎、Page/Network/Fetch 连接、实际请求回调/动作确认、元素隐藏和 scriptlet 状态，复制报告同样包含；不计入自动测试的临时连接。注册成功与新文档执行分别记录，执行计数只记录同步调用，无异常不保证全部规则效果成功。请求确认数包含正常放行，不等同拦截数。

内置测试增加 2 项，合计 17 个检查和 1 组未覆盖。初次页面建立连接，确认注册后自动进入新文档；检查站点首个脚本之前的常量/隔离世界存储、别名例外、JSON 清理与 Fetch 干预，并核对服务器未收到被替代请求。每轮地址及端口独立，scriptlet 测试只作用于该完整地址前缀。

本轮已在裸 V8 与桌面 Chrome 验证，未安装到手机或运行 Android 设备测试。

## 0.4.65：广告替代资源与媒体响应

资源目录从 8 种扩展到 46 种，保留固定上游正文及别名。新增 IMA、GPT、AdsByGoogle、Prebid、Amazon 与常见分析脚本兼容桩，空 iframe、MP3/MP4、VAST/VMAP；资源类型限制仍生效。未接入 trusted IMA DAI、带参数 click2load 与按类型动态生成的 empty，不把这些资源误标为支持。

生产 Java 响应构造器支持单段 Range（206）、不满足范围（416）、后缀范围和 HEAD；If-Range 没有匹配验证器时返回完整 200，非法或多段范围可忽略为完整响应。只提取有长度限制的 Range/If-Range 字段，不复制浏览器凭证或远程响应头。有效 Origin 的回显与 Content-Range 暴露支持跨源读取，CSP/SRI 仍可能拒绝资源。

内置一键测试新增 SDK 回调、空 iframe/XML、媒体解码、范围请求/HEAD 四项，共 21 项检查和 1 组未覆盖。每项分别与原始服务器命中记录核对；SDK 只验证 IMA/GPT/AdsByGoogle/Analytics 的代表性接口。桌面 Chrome 通过实际 Fetch 入口调用生产 Java 响应构造器，并执行同一份网页测试代码。尚未安装或验证 Android 实机。

## 0.4.66：框架 Scriptlet 与早期连接

普通 scriptlet 扩展到 HTTP(S) 同源、跨源及嵌套框架；脚本匹配当前框架 URL，站点暂停按顶层站点判断。opaque 来源、无法确认的祖先、内部页及非本次诊断路径仍不注入。测试会话只额外允许同端口、同随机路径的 localhost 框架。

仅当存在可执行 scriptlet 程序时启用广告专属的 iframe 自动附加。跨进程框架先注册 MAIN/ISOLATED 程序和递归附加，再恢复执行；准备最多等待 2.5 秒，失败即恢复并清理，清理超时关闭广告连接。关闭时从子级清理注册再断开，外部销毁的会话只丢弃本地状态。未向 worker 附加；没有给 scriptlet 增加原生桥，也未将子会话事件混入根请求/执行环境表。

观察到标签页且规则就绪时立即尝试连接，不再只等下一次一秒巡检。首次导航仍可能早于规则加载或连接建立；已打开文档不补跑，刷新后验证。OOPIF 网络过滤和元素隐藏尚未接入，本批不能当作完整框架过滤支持。

一键测试新增同源、跨源和嵌套框架首个页面脚本的执行结果，核对来源窗口、URL、Origin 和服务器三次请求，共 22 项检查及 1 组未覆盖。


## 0.4.67：跨进程框架网络过滤与元素隐藏

iframe 自动附加不再依赖是否存在 scriptlet。每个跨进程框架使用独立的 Page/Network/Fetch、隔离环境和 DOM/CSS 通道；阻断、例外、参数清理、替代资源及静态/动态/过程式元素隐藏复用已有实现。请求动作带原会话 ID，框架继承可信父链的顶层站点例外，成功拦截进入当前顶层页面的计数和来源记录。

父链不明、opaque 来源或顶层导航过程放行；页面变更使未完成的旧匹配结果失效。销毁与关闭释放暂停请求并清理注册、绑定、样式，不对已消失的框架继续操作。手动选择元素的范围仍为顶层页面。

一键测试现为 24 项和 1 组未覆盖，增加框架网络过滤及元素隐藏，并核对顶层和三个框架共 4 次阻断。生产 Java 会话已在桌面 Chrome 通过真实跨进程协议、uBO 规则、页面执行器及请求证据验证；Android 真机待用户安装验证。


## 0.4.68：自测规则串扰与净化记录校验

修复临时 `no-fetch-if` 规则把所有绝对 HTTP fetch 都匹配成空响应的问题，改用本轮唯一测试路径；补查正常绝对地址请求。记录校验对齐日志移除查询参数的行为，仍严格要求顶层 1 次、同源/嵌套 2 次、跨源 1 次及正确订阅/规则，失败时给出实际数量。

桌面集成现在同时运行生产 Java 会话、实际日志净化、完整网页自测及 scriptlet，重现并修复 XML/媒体失败；旧的无 scriptlet 框架测试保留。Android 新包待复测，一键检查仍为 24 项和 1 组未覆盖。

## 2026-11-27 六项能力补齐记录

已实现并经主机 / JVM / 桌面 Chrome（`Chrome/156.0.8078.47`）验证以下 6 项能力：

1. **OOPIF 原生同步继承**：[AdBlockSession.java](../app/src/main/java/io/github/chromix/AdBlockSession.java)、[AdBlockScriptlets.java](../app/src/main/java/io/github/chromix/AdBlockScriptlets.java)、[NativeDevToolsBridge.java](../app/src/main/java/io/github/chromix/NativeDevToolsBridge.java) 与 arm64 原生桥 [devtools_bridge.cpp](../app/src/main/cpp/devtools_bridge.cpp) / [devtools_cbor.h](../app/src/main/cpp/devtools_cbor.h) 同步继承广告拦截 `MAIN`/`ISOLATED` scriptlet、CBOR `Fetch.enable` 与含 Worker 的 `Target.setAutoAttach`。
2. **主文档 `$removeparam` 与 Strict Blocking**：[AdBlockFrames.java](../app/src/main/java/io/github/chromix/AdBlockFrames.java) 将主文档上下文绑定到目标 URL；[AdBlockRequestAction.java](../app/src/main/java/io/github/chromix/AdBlockRequestAction.java) 以 `307` 剥离追踪参数，并在主文档规则命中时返回带 `script-src 'none'` CSP 的中文拦截页（支持按站点 10 分钟临时放行）。
3. **`$popup` / `$popunder` 拦截**：[compiler.js](core/compiler.js)、[engine.js](core/engine.js) 与 [AdBlockSession.java](../app/src/main/java/io/github/chromix/AdBlockSession.java) 监听 `Target.setDiscoverTargets` / `Target.targetCreated` / `Target.targetInfoChanged`，对命中规则的弹窗标签页执行 `Target.closeTarget`。
4. **Worker / Service Worker 与 WebSocket 覆盖**：[AdBlockFrameTargets.java](../app/src/main/java/io/github/chromix/AdBlockFrameTargets.java) 与 [AdBlockSession.java](../app/src/main/java/io/github/chromix/AdBlockSession.java) 附加 `worker` / `service_worker` / `shared_worker` 并启用 `Fetch`；[scriptlets.js](core/scriptlets.js) 为编译后的 `$websocket` 规则注入 `MAIN` 世界同步 `GuardedWebSocket` 包装。
5. **页面过滤与高级规则**：[cosmetic-runtime.js](page/cosmetic-runtime.js) 支持开放 Shadow DOM 扫描与样式注入；[procedural-runtime.js](page/procedural-runtime.js) 支持可恢复的内联 `!important` 覆盖；[element-picker.js](page/element-picker.js) 支持穿透同源 iframe 选元素与向上回到 `frameElement`；编译与响应阶段支持 `$csp`、`$permissions` 及 uBO 语法 `##^responseheader(...)`（通过 `Fetch.continueResponse` 修改，仅在存在响应修饰规则时启用 `Response` 阶段暂停）；`trusted-*` scriptlet 仅对 `user-rules` 放行。
6. **验证范围区分**：
   - 主机 / JVM / C++ ASan+UBSan（针对 Chrome `158.0.8127.42` `libchrome.so`）/ 桌面 Chrome `156.0.8078.47`：`tools/tests/test_adblock_bundle.mjs` + `selftest`（33/33）、`npm test --prefix adblock`（115/115，含 Shadow DOM、内联 `!important`、同源 iframe 取元素）、`ADBLOCK_TEST_FRAME_PHASE=ready node --test tools/tests/test_adblock_frames_browser.mjs`（5/5）、`:app:testDebugUnitTest :app:assembleDebug :app:lintDebug` 全部通过。
   - 真机状态：已通过 ADB 安装到 Android 16 `dali`（arm64，Chrome `158.0.8127.42`），APK SHA-256 `efa291c71cb68c538928c79a8105e97f0a25f4224d7050811bd52d2bb0d6d13f`，`libchromeprobe_devtools.so` SHA-256 `88840777826d6df10a2229a71770b7b28e84cb6cb7e9e894c715e29ee759e09d`；因设备处于锁屏状态，真机冷启动与内置 24 项自测待解锁后复测。
