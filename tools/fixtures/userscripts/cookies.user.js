// @noframes
// @inject-into content
// @run-at document-end
// @grant GM.cookie
// @grant GM_cookie
// @connect 127.0.0.1
// ==/UserScript==
(async () => {
  'use strict';
__CHECK__
  const root = new URL('./', location.href).href;
  // This run owns only these names and this exact path; never enumerate real site Cookies.
  const cookiePath = new URL(root).pathname + 'cookies';
  const cookiePrefix = '__chrome_userscripts_test_' + new URL(root).pathname.split('/').at(-2) + '_';
  const cookieOptions = suffix => ({ name: cookiePrefix + suffix, path: cookiePath,
    secure: false, expirationDate: Date.now() / 1000 + 60 });
  const cleanCookie = async name => {
    // Also clean ordinary Cookies through the DOM if the native channel fails.
    document.cookie = name + '=; Max-Age=0; Path=' + cookiePath;
    await GM.cookie.delete({ name });
  };
  await check('cookie_modern', async () => {
    const options = cookieOptions('modern');
    try {
      const pending = GM.cookie.set({ ...options, value: 'modern' });
      assert(pending && typeof pending.then === 'function', '现代 Cookie 接口没有返回 Promise');
      assert(await pending === undefined, '写入成功应返回 undefined');
      const found = await GM.cookie.list({ name: options.name, path: cookiePath });
      assert(Array.isArray(found) && found.length === 1 && found[0].value === 'modern', 'Cookie 写入或读取失败');
      assert(found[0].httpOnly === false && found[0].hostOnly === true, 'Cookie 属性错误');
      assert(await GM.cookie.delete({ name: options.name }) === undefined, '删除成功应返回 undefined');
      assert((await GM.cookie.list({ name: options.name })).length === 0, '删除后仍能读取 Cookie');
    } finally { await cleanCookie(options.name); }
  }, 30000);
  await check('cookie_legacy', async () => {
    const options = cookieOptions('legacy');
    const invoke = (method, details) => new Promise((resolve, reject) => {
      const returned = GM_cookie[method](details, function (...args) {
        try {
          assert(this === undefined && args.length === (method === 'list' ? 2 : 1), 'Cookie 回调参数或 this 错误');
          const error = args[method === 'list' ? 1 : 0];
          if (error) reject(new Error(error)); else resolve(method === 'list' ? args[0] : undefined);
        } catch (error) { reject(error); }
      });
      assert(returned === undefined, '传统 Cookie 接口应同步返回 undefined');
    });
    try {
      const details = { ...options, value: 'legacy' };
      const pending = invoke('set', details);
      details.value = 'changed-after-call';
      await pending;
      const found = await invoke('list', { name: options.name });
      assert(found.length === 1 && found[0].value === 'legacy', 'Cookie 参数未按调用时复制');
      await invoke('delete', { name: options.name });
      assert((await invoke('list', { name: options.name })).length === 0, '传统删除失败');
    } finally { await cleanCookie(options.name); }
  }, 30000);
  await check('cookie_scope', async () => {
    const denied = root + 'outside-script-scope';
    let modernRejected = false;
    try { await GM.cookie.list({ url: denied }); } catch (_) { modernRejected = true; }
    assert(modernRejected, '现代 Cookie 接口未拒绝脚本范围外的 URL');
    await new Promise((resolve, reject) => GM_cookie.list({ url: denied }, (cookies, error) => {
      try { assert(cookies === undefined && typeof error === 'string' && error.length > 0, '传统 Cookie 接口未返回权限错误'); resolve(); }
      catch (failure) { reject(failure); }
    }));
    const options = cookieOptions('http_only');
    try {
      let rejected = false;
      try { await GM.cookie.set({ ...options, value: 'test', httpOnly: true }); } catch (_) { rejected = true; }
      assert(rejected, '未授权时不应允许创建 HttpOnly Cookie');
    } finally { await cleanCookie(options.name); }
  }, 30000);
  document.documentElement.dataset.complete = 'yes';
})();
