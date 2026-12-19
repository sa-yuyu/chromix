# Chrome 稳定版原生适配表

[chrome_build.h](chrome_build.h) 定义 `Build` 结构。每个 arm64 ELF Build ID 在对应的 `chrome_<主版本>.h` 中单独记录，禁止跨 Build ID 复用偏移。

1. 从仓库根目录运行 `python3 tools/chrome_candidates.py /path/to/libchrome.so`。[离线工具](../../../../../tools/chrome_candidates.py) 仅生成候选，不能替代真机验证。
2. 逐项核对 ABI、入口指令和相关结构，只将该构建中通过真机验证的功能写入版本表。[动态定位](chrome_dynamic.h)的下载确认和 iframe 直投只登记各自的能力标记，下载回调和释放函数须成对验证。
3. 新增主版本时，参照 [chrome_159.h](chrome_159.h) 建表，在 [chrome_resolver.h](chrome_resolver.h) 中引入新表并更新 `findBuild`。
