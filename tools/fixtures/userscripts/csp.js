// The site permits only same-origin external scripts; it does not permit inline script or eval.
const realm = __REALM__;
const before = document.readyState === 'loading' && !document.documentElement?.dataset.siteRan;
if (realm !== 'content') unsafeWindow['__selftestCsp_' + realm] = 42;
else window.__selftestCsp_content = 42;
const reportCsp = async () => {
  try {
    const data = document.documentElement.dataset;
    if (!before || data.siteRan !== 'yes') throw new Error('没有在 CSP 页面站点脚本之前执行');
    if (data.inlineRan === 'yes') throw new Error('夹具未启用严格 CSP');
    if (GM_info !== GM.info || GM_info.script.injectInto !== realm || GM_info.isIncognito !== false) {
      throw new Error('声明环境、信息对象或普通标签标记错误');
    }
    if (realm === 'content') {
      if (data.contentSeen !== 'false' || GM_info.injectInto !== 'content') throw new Error('隔离环境泄漏到页面');
    } else if (data[realm + 'Seen'] !== 'true' || GM_info.injectInto !== 'page') throw new Error('页面环境早期通信失败');
    const token = String(performance.timeOrigin);
    await GM.setValue('__cspRoundtrip', token);
    if (await GM.getValue('__cspRoundtrip') !== token) throw new Error('原生存储往返失败');
    await record({ ok: true, message: '严格 CSP 下早期执行、环境隔离及原生存储往返通过；不代表样式/脚本元素可绕过 CSP' });
  } catch (error) { await record({ ok: false, message: error.message }); }
};
if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', reportCsp, { once: true });
else reportCsp();
