# Chrome 原生入口定位与验证

[ChromixPolicy.isBrowser](../../java/io/github/chromix/core/ChromixPolicy.java) 识别稳定版、Beta 和 Dev。三个渠道共用 arm64 动态定位逻辑。稳定版是日常验收基线，Beta 参与[双版本回归](../../../../../tools/TESTING.md#comparing-stable-chrome-and-chrome-beta)。Dev 的真机覆盖单独记录。

[chrome_build.h](chrome_build.h) 定义 `Build`。[chrome_158.h](chrome_158.h) 和 [chrome_159.h](chrome_159.h) 保留历史构建信息，用于回归和一致性核对。当前库的结构校验决定入口能否启用。[chrome_cache.h](chrome_cache.h) 按主版本、ELF Build ID 和规则版本隔离缓存。禁止跨构建复用偏移。

1. 从仓库根目录运行 `python3 tools/chrome_candidates.py /path/to/libchrome.so`。[离线工具](../../../../../tools/chrome_candidates.py) 仅生成候选，不能替代真机验证。
2. 下载确认、iframe 直投和[子框架继承](chrome_resolver.h)按当前库动态定位。继承表中的历史偏移只用于离线回归。校验会话布局、脚本复制循环和 Observer 回调后方可启用继承。缓存按 Build ID、主版本及规则版本隔离。
3. 广告 Page 恢复从当前库的 `AttachToAgent` 定位分配器和深拷贝入口，独立复核已有构建签名。广告根会话先登记锚点，在默认 `Page.enable` 和应答后的 `Page.getFrameTree` 入口读取两次状态。只接受唯一新增的布尔真值。历史字段只用于一致性检查，不能替代实际采样。会话移除时丢弃识别结果，跨进程不缓存字段编号。
4. 继承定位失败时，依赖继承的广告 Page 恢复也不可用。脚本保留 CDP 路径，广告会话在确认继承降级后提前连接浏览器级 Fetch。仅关闭 Page 恢复时仍要核对普通继承。服务就绪、下载确认和冷启动恢复等入口分别检查。
5. [原生回归](../../../test/cpp/devtools_native_test.cpp)覆盖字段差异、缓存、异常和动态定位。从仓库根目录运行 `python3 -B tools/test cpp --all` 检查可发现的缓存样本，另按[离线验证说明](../../../../../tools/TESTING.md#native-library-checks)核对固定样本。离线匹配无法验证 Blink 语义，还需在授权机上验证 `adblock.lifecycle.frames`、关闭路径和双层跨进程框架。
