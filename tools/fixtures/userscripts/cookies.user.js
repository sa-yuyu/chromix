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
  // This run owns only these names and the randomized fixture paths; never enumerate real site Cookies.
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
    const options = { ...cookieOptions('modern'), storeId: '0' };
    try {
      const pending = GM.cookie.set({ ...options, value: 'modern' });
      assert(pending && typeof pending.then === 'function', '现代 Cookie 接口没有返回 Promise');
      assert(await pending === null, '写入成功应返回 null');
      const found = await GM.cookie.list({ name: options.name, path: cookiePath, storeId:'0' });
      assert(Array.isArray(found) && found.length === 1 && found[0].storeId === '0' && found[0].value === 'modern', 'Cookie 写入或读取失败');
      assert(found[0].httpOnly === false && found[0].hostOnly === true, 'Cookie 属性错误');
      assert(await GM.cookie.delete({ name: options.name, storeId: '0' }) === null, '删除成功应返回 null');
      assert((await GM.cookie.list({ name: options.name })).length === 0, '删除后仍能读取 Cookie');
      assert(await GM.cookie.delete({ name: options.name, storeId: '0' }) === null, '重复删除不存在的目标失败');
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
    // The randomized parent is visible at this URL but outside the exact @include for mutations.
    const pair = cookieOptions('paths');
    const parent = new URL(root).pathname;
    try {
      document.cookie = pair.name + '=parent; Max-Age=60; Path=' + parent;
      await GM.cookie.set({ ...pair, value: 'child' });
      assert((await GM.cookie.list({ name: pair.name })).length === 2, '同名多路径夹具未就绪');
      await GM.cookie.delete({ name: pair.name });
      const remaining = await GM.cookie.list({ name: pair.name });
      assert(remaining.length === 1 && remaining[0].path === parent, '删除影响了脚本作用域外的项');
    } finally {
      document.cookie = pair.name + '=; Max-Age=0; Path=' + parent;
      await cleanCookie(pair.name);
    }
    const invalid = cookieOptions('invalid');
    try {
      for (const [method, details] of [['list', { name:4 }], ['list', { name: invalid.name, unknown: true }], ['delete', {}],
        ['set', { ...invalid, value: 'fixture', unknown: true }], ['delete', { name: invalid.name, unknown: true }]]) {
        const reason = await GM.cookie[method](details).then(() => null, e => e);
        assert(reason instanceof TypeError, '现代接口应以 TypeError 拒绝非法参数');
        const args = await new Promise(resolve => GM_cookie[method](details, (...args) => resolve(args)));
        assert(args.length === (method === 'list' ? 2 : 1) && typeof args.at(-1) === 'string' && args.at(-1),
          '传统接口未报告非法参数');
      }
      assert((await GM.cookie.list({ name: invalid.name })).length === 0, '非法参数意外写入');
    } finally { await cleanCookie(invalid.name); }
    const options = cookieOptions('http_only');
    try {
      let rejected = false;
      try { await GM.cookie.set({ ...options, value: 'test', httpOnly: true }); } catch (_) { rejected = true; }
      assert(rejected, '未授权时不应允许创建 HttpOnly Cookie');
    } finally { await cleanCookie(options.name); }
  }, 30000);
  document.documentElement.dataset.complete = 'yes';
})();
