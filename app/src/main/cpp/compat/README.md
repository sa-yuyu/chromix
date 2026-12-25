# Chrome 稳定版原生适配表

[chrome_build.h](chrome_build.h) 定义 `Build` 结构。已验收的 arm64 ELF Build ID 在对应的 `chrome_<主版本>.h` 中单独记录，禁止跨 Build ID 复用偏移。

1. 从仓库根目录运行 `python3 tools/chrome_candidates.py /path/to/libchrome.so`。[离线工具](../../../../../tools/chrome_candidates.py) 仅生成候选，不能替代真机验证。
2. 下载确认、iframe 直投和[子框架继承](chrome_resolver.h)按当前库动态定位。继承表中的历史偏移只用于离线回归。校验会话布局、脚本复制循环和 Observer 回调后方可启用继承。缓存按 Build ID、主版本及规则版本隔离。
3. 广告 Page 恢复从当前库的 `AttachToAgent` 定位分配器和深拷贝入口，独立复核已有构建签名。广告根会话先登记锚点，在默认 `Page.enable` 和应答后的 `Page.getFrameTree` 入口读取两次状态。只接受唯一新增的布尔真值。历史字段只用于一致性检查，不能替代实际采样。会话移除时丢弃识别结果，跨进程不缓存字段编号。
4. [原生回归](../../../test/cpp/devtools_native_test.cpp)覆盖字段差异、缓存、异常和动态定位。使用 `extras/tools/scripts/test cpp --all` 复核本机样本。离线匹配无法验证 Blink 语义，还需在授权机上验证 `adblock.lifecycle.frames`、关闭路径和双层跨进程框架矩阵。
