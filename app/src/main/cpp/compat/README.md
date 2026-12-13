# Chrome 稳定版原生适配

每个 arm64 ELF Build ID 在 `chrome_<主版本>.h` 中对应一条 `Build`。新增主版本时在 `chrome_resolver.h` 引入对应表并更新 `findBuild`。运行时对下载确认与子框架继承仅按 Build ID 查表、复核 ABI 和指令，不扫描未知构建；冷启动恢复在未命中已验证记录时，仅对稳定版通过 `Java_J_N_VJ` 与 `"Navigation.LoadIfNecessaryType"` 进行受控动态定位，校验失败则回退 CDP 补刷。

从仓库根目录运行离线工具，需要 Python 3.9+ 和 GNU readelf：

```sh
python3 tools/chrome_candidates.py /path/to/libchrome.so
python3 tools/chrome_candidates.py --cpp restore --cpp download /path/to/libchrome.so
```

默认输出 JSON。`--cpp` 只为指定功能生成候选初始化器，零个或多个匹配时拒绝生成。输出仅供实验包使用，不自动修改正式记录。只验收恢复时用 `--cpp restore`，其余字段留空。下载回调与释放函数必须成对验证。

子框架继承需单独用宿主机 `Image::locate` 对照虚表、会话布局与函数签名，并核对 Observer ABI。桌面恢复、外链首段注入、一次性直链和 302、取消及两层跨进程 iframe 的真机验收要求见 [AGENTS.md](../../../../../AGENTS.md)。仅将对应构建已通过验收的功能写入正式表。

## Chrome 159.0.8154.80

稳定版 `815408004`（arm64-v8a）的冷启动恢复、下载确认和子框架继承已通过真机验证，记录见 [chrome_159.h](chrome_159.h)。该构建的 `state_cookie` 偏移为 `0x120`，与已适配的 158 构建（`0x130`）不同。
