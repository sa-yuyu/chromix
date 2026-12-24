# Chrome 稳定版原生适配表

[chrome_build.h](chrome_build.h) 定义 `Build` 结构。已验收的 arm64 ELF Build ID 在对应的 `chrome_<主版本>.h` 中单独记录，禁止跨 Build ID 复用偏移。

1. 从仓库根目录运行 `python3 tools/chrome_candidates.py /path/to/libchrome.so`。[离线工具](../../../../../tools/chrome_candidates.py) 仅生成候选，不能替代真机验证。
2. 下载确认、iframe 直投和[子框架继承](chrome_resolver.h)按当前库动态定位。继承表中的历史偏移只用于离线回归。校验会话布局、脚本复制循环和 Observer 回调后方可启用继承。缓存按 Build ID、主版本及规则版本隔离。
3. 广告 Page 状态恢复单独核验 Blink 字段和分配器。为已验收的 Page 恢复新增主版本记录时，参照 [chrome_159.h](chrome_159.h) 建表，在 [chrome_resolver.h](chrome_resolver.h) 中引入新表并更新 `findBuild`。
