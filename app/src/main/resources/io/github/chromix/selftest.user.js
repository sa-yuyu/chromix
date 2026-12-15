// ==UserScript==
// @name 内置自动测试
// @namespace chrome-userscripts-selftest
// @version 1
// @include __INCLUDE__
// @run-at document-end
// @inject-into content
// @connect localhost
// @require data:application/javascript,const%20selftestDependency%20%3D%2042%3B
// @resource inline data:text/plain;charset=utf-8,%E4%B8%AD%E6%96%87+ok%20%F0%9F%98%80
// @resource bytes data:application/octet-stream;base64,AAH/
// @grant GM_getValue
// @grant GM_info
// @grant GM_futureSelfTestApi
// @grant GM.futureSelfTestApi
// @grant GM_setValue
// @grant GM_deleteValue
// @grant GM_listValues
// @grant GM_addValueChangeListener
// @grant GM_removeValueChangeListener
// @grant GM_addStyle
// @grant GM_addElement
// @grant GM_getResourceText
// @grant GM_getResourceURL
// @grant GM_registerMenuCommand
// @grant GM_unregisterMenuCommand
// @grant GM_xmlhttpRequest
// @grant GM_log
// @grant GM.log
// @grant GM_openInTab
// @grant GM.openInTab
// @grant GM_notification
// @grant GM.notification
// @grant GM_setClipboard
// @grant GM.setClipboard
// @grant GM_getTab
// @grant GM.getValue
// @grant GM.setValue
// @grant GM.deleteValue
// @grant GM.getValues
// @grant GM.setValues
// @grant GM.deleteValues
// @grant GM.listValues
// @grant GM.getResourceUrl
// @grant GM.getTab
// @grant GM.saveTab
// @grant GM.getTabs
// @grant GM.xmlHttpRequest
// @grant GM_cookie
// @grant GM.cookie
// @grant GM_download
// @grant GM.download
// @grant window.onurlchange
// ==/UserScript==
return (async () => {
  'use strict';
  const root = __ROOT__;
  const heavy = __HEAVY__;
  const groups = new Set(__GROUPS__);
  const hasGroup = g => groups.has('all') || groups.has(g);
  const rows = GM_getValue('__report', {});
  const status = document.getElementById('status'), output = document.getElementById('results');
  status.dataset.started = 'yes';
  const assert = (value, message) => { if (!value) throw new Error(message); };
  const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
  const downloadWithProgress = __DOWNLOAD_CHECK__;
  const bounded = (promise, ms = 6500) => new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('等待操作完成超时')), ms);
    Promise.resolve(promise).then(value => { clearTimeout(timer); resolve(value); }, error => { clearTimeout(timer); reject(error); });
  });
  const render = () => { output.textContent = Object.entries(rows).map(([id, row]) => `${row.skipped ? '–' : row.ok ? '✓' : '✕'} ${id}${row.durationMs >= 0 ? ` (${row.durationMs}ms)` : ''} · ${row.message}`).join('\n'); };
  const report = async (id, ok, message, skipped = false, durationMs = -1) => {
    rows[id] = { ok, skipped, durationMs, message: String(message).slice(0, 300) }; render();
    await bounded(GM.setValue('__report', rows));
  };
  const check = async (id, work, timeout = 6500) => {
    status.textContent = '正在测试：' + id;
    const t0 = performance.now();
    try {
      await bounded(Promise.resolve().then(work), timeout);
      await report(id, true, '通过', false, Math.round(performance.now() - t0));
    } catch (error) {
      await report(id, false, error.message || error.error || String(error), false, Math.round(performance.now() - t0));
    }
  };
  const frameStage = __FRAME_STAGE__;
  const lifecycleCheck = __LIFECYCLE_CHECK__;
  const finish = () => {
    // Native teardown may happen before the acknowledgement; use the legacy final write.
    GM_setValue('__done', true);
    render(); status.textContent = '脚本用例已结束，返回模块设置查看完整报告。';
  };
  const lifecycleOptions = { check, assert, status, root, report, finish };
  const browserCheck = __BROWSER_CHECK__;
  const browserOptions = { check, report, rows, assert, wait, bounded, status, system: __SYSTEM__, root };
  if (new URL(location.href).searchParams.get('phase') === '2') {
    if (await GM.getValue('__historyPending', false)) { await lifecycleCheck(lifecycleOptions); return; }
    if (hasGroup('storage_net')) await browserCheck({ ...browserOptions, phase: 'restore' });
    if (hasGroup('storage_net') && heavy) {
      await check('capacity_restore', async () => {
        const values = await GM.getValues(['capacity_value', 'capacity_key_299', '键'.repeat(600)]);
        assert(values.capacity_value === '容量😀'.repeat(300000), '大容量存储刷新后内容变化');
        assert(values.capacity_key_299 === 299 && values['键'.repeat(600)] === 'long key', '多键或长键读取失败');
      }, 60000);
    }
    if (hasGroup('lifecycle')) {
      await check('reload', async () => {
        assert((await GM.getValue('persist')).text === '跨文档保留', '刷新后 GM 数据丢失');
        assert((await GM.getTab()).marker === 'selftest', '刷新后标签页数据丢失');
        const numbers = await GM.getValues(['nan', 'positive', 'negative']);
        assert(Number.isNaN(numbers.nan) && numbers.positive === Infinity && numbers.negative === -Infinity, '刷新后特殊数值丢失');
      });
    }
    if (hasGroup('frames')) await frameStage({ bounded, wait });
    if (hasGroup('lifecycle')) { await lifecycleCheck(lifecycleOptions); return; }
    finish(); return;
  }
  await report('inject', true, '已通过实际 Chrome 文档入口注入，并完成原生存储往返', false, 0);
  if (hasGroup('core')) {
    await check('info', () => {
      assert(typeof GM_futureSelfTestApi === 'undefined' && typeof GM.futureSelfTestApi === 'undefined', '未知授权不应阻止运行或暴露接口');
      assert(GM_info.platform.os === 'android' && !!GM_info.platform.browserVersion, '缺少宿主信息');
      assert(GM_info.injectInto === 'content' && Object.isFrozen(GM_info.script.grants), '运行环境或元数据只读性错误');
      assert(GM_info.userAgent === navigator.userAgent && GM_info.uuid, 'UA 或脚本标识错误');
    });
    await check('dom', async () => {
      const style = GM_addStyle('#selftest-element { color: rgb(17, 34, 51); }');
      const otherStyle = GM_addStyle('');
      const node = GM_addElement(document.body, 'div', { id: 'selftest-element', textContent: 'DOM 测试' });
      assert(node instanceof Element && await node === node && style instanceof Element, 'DOM 返回值错误');
      assert(style.id && otherStyle.id && style.id !== otherStyle.id, '样式 ID 缺失或重复');
      assert(await style === style && !Object.hasOwn(style, 'then'), '样式 thenable 未正确解除');
      assert(getComputedStyle(node).color === 'rgb(17, 34, 51)', '样式没有生效'); node.remove(); style.remove(); otherStyle.remove();
    });
  }
  if (hasGroup('storage_net')) {
  await browserCheck({ ...browserOptions, phase: 'main' });
  if (heavy) {
    await check('storage_capacity', async () => {
      const values = { capacity_value: '容量😀'.repeat(300000), ['键'.repeat(600)]: 'long key' };
      for (let i = 0; i < 300; i++) values['capacity_key_' + i] = i;
      await GM.setValues(values);
      assert((await GM.getValue('capacity_value')) === values.capacity_value, '大容量存储往返不一致');
      assert((await GM.listValues()).filter(key => key.startsWith('capacity_key_')).length === 300, '多键存储丢失');
    }, 60000);
  }
  await check('storage', async () => {
    GM_setValue('legacy', { text: '中文', items: [1, true] });
    assert(GM_getValue('legacy').text === '中文', '传统读写错误');
    await GM.setValue('modern', { nested: ['值', 42] });
    const value = await GM.getValue('modern'); value.nested[0] = 'changed';
    assert((await GM.getValue('modern')).nested[0] === '值', '存储未复制');
    await GM.setValue('undefined', undefined);
    assert(GM_getValue('undefined', 1) === undefined && GM_listValues().includes('undefined'), 'undefined 存储错误');
    GM_deleteValue('legacy'); await GM.deleteValue('modern');
    assert(!GM_listValues().includes('legacy') && ! (await GM.listValues()).includes('modern'), '删除失败');
  });
  await check('storage_numbers', async () => {
    await GM.setValues({ nan: NaN, positive: Infinity, negative: -Infinity });
    const values = await GM.getValues(['nan', 'positive', 'negative']);
    assert(Number.isNaN(values.nan) && values.positive === Infinity && values.negative === -Infinity, '特殊数值被转换为 null');
    let calls = 0;
    const id = GM_addValueChangeListener('nan', () => calls++);
    try { await GM.setValue('nan', NaN); assert(calls === 0, '重复 NaN 写入不应触发监听'); }
    finally { GM_removeValueChangeListener(id); }
  });
  await check('batch', async () => {
    await GM.setValues({ one: 1, two: '二' });
    const values = await GM.getValues({ one: 0, two: '', missing: 3 });
    assert(values.one === 1 && values.two === '二' && values.missing === 3, '批量读写或默认值错误');
    await GM.deleteValues(['one', 'two']); assert(!GM_listValues().includes('one'), '批量删除失败');
  });
  await check('listener', async () => {
    let events = []; const callback = (...args) => events.push(args);
    const id = GM_addValueChangeListener('watched', callback);
    try {
      assert(GM_addValueChangeListener('watched', callback) === id, '重复监听未复用标识');
      await GM.setValue('watched', 7);
      assert(events.length === 1 && events[0][2] === 7 && events[0][3] === false, '本地值变化事件错误');
      GM_removeValueChangeListener(id); await GM.setValue('watched', 8);
      assert(events.length === 1, '移除监听后仍然收到事件');
    } finally { GM_removeValueChangeListener(id); }
    const order = [], original = { marker: 'listener' };
    let second;
    const first = GM_addValueChangeListener('listenerObject', (_key, _old, value) => {
      assert(value === original, '本地监听应收到原始新值');
      order.push('first'); GM_removeValueChangeListener(second);
    });
    second = GM_addValueChangeListener('listenerObject', () => order.push('second'));
    try {
      await GM.setValue('listenerObject', original);
      assert(order.join(',') === 'first,second', '监听回调应按触发时的快照执行');
    } finally { GM_removeValueChangeListener(first); GM_removeValueChangeListener(second); }
  });
  await check('resources', async () => {
    assert(selftestDependency === 42, '@require 未执行');
    assert(GM_getResourceText('inline') === '中文+ok 😀', '资源文本解码错误');
    const inline = GM_getResourceURL('inline');
    assert(inline.startsWith('data:') && await GM.getResourceUrl('inline', false) === inline, '资源 URL 错误');
    const url = GM_getResourceURL('bytes', true);
    assert(url.startsWith('blob:') && await GM.getResourceUrl('bytes', true) === url, 'blob URL 未缓存');
    const bytes = [...new Uint8Array(await (await fetch(url)).arrayBuffer())];
    assert(JSON.stringify(bytes) === '[0,1,255]', '二进制资源内容错误');
    assert(GM_getResourceText('missing') === undefined, '未知资源应返回 undefined');
  });
  await check('menu', async () => {
    let clicked = false;
    const id = GM_registerMenuCommand('内置菜单测试', () => { clicked = true; },
      { id: 'selftest-menu', title: '自动验证回调', autoClose: false });
    try { for (let i = 0; i < 50 && !clicked; i++) await wait(100); assert(clicked, '原生菜单回调未到达'); }
    finally { GM_unregisterMenuCommand(id); }
  });
  await check('tabdata', async () => {
    await GM.saveTab({ marker: 'selftest' });
    const value = await new Promise(resolve => GM_getTab(resolve));
    assert(value.marker === 'selftest', '传统标签页数据读取错误');
    assert(Object.values(await GM.getTabs()).some(tab => tab.marker === 'selftest'), '标签页列表缺少数据');
  });
  // This run owns only these names and this exact path; never enumerate real site Cookies.
  const cookiePath = new URL(root).pathname + 'suite';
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
  await check('xhr_json', async () => {
    const response = await GM.xmlHttpRequest({ url: root.replace('127.0.0.1', 'localhost') + 'json', responseType: 'json', anonymous: true });
    assert(response.status === 200 && response.response.ok === true, '跨主机 JSON 请求失败');
  });
  if (heavy) {
  await check('xhr_capacity', async () => {
    const text = '容量😀'.repeat(70000);
    const echoed = await GM.xmlHttpRequest({ method: 'POST', url: root + 'echo-large', data: text, anonymous: true });
    assert(echoed.responseText === text && echoed.response === text, '大正文或 UTF-8 分块响应错误');
    const binary = await GM.xmlHttpRequest({ url: root + 'large-binary', responseType: 'arraybuffer', anonymous: true });
    const bytes = new Uint8Array(binary.response);
    assert(bytes.length === 1024 * 1024 + 3, '大二进制响应长度错误');
    for (let i = 0; i < bytes.length; i++) assert(bytes[i] === ((i * 31 + 7) & 255), '大二进制内容错误');
  }, 60000);
  }
  const downloadPrefix = 'chrome-userscripts-selftest-' + new URL(root).pathname.split('/').at(-2);
  await check('xhr_identity', async () => {
    const response = await GM.xmlHttpRequest({ url: root + 'request-info', responseType: 'json', anonymous: true });
    assert(response.response.headers['user-agent'] === navigator.userAgent, '默认 UA 与浏览器不一致');
    if (navigator.userAgentData) {
      assert(response.response.headers['sec-ch-ua-mobile'] === (navigator.userAgentData.mobile ? '?1' : '?0'), '移动端标识不一致');
      assert(response.response.headers['sec-ch-ua-platform'] === JSON.stringify(navigator.userAgentData.platform), '平台标识不一致');
    }
    const custom = await GM.xmlHttpRequest({ url: root + 'request-info', method: 'PROPFIND',
      headers: { 'uSeR-aGeNt': 'Userscript-custom-UA' }, data: '自定义方法', responseType: 'json', anonymous: true });
    assert(custom.response.method === 'PROPFIND' && custom.response.body === '自定义方法', '自定义方法或正文错误');
    assert(custom.response.headers['user-agent'] === 'Userscript-custom-UA', '自定义 UA 被默认值覆盖');
  });
  await check('xhr_stream_body', async () => {
    const bytes = new TextEncoder().encode('流正文 中文 😀');
    const body = new ReadableStream({ start(controller) {
      controller.enqueue(bytes.slice(0, 5)); controller.enqueue(bytes.slice(5)); controller.close();
    } });
    const response = await GM.xmlHttpRequest({ url: root + 'echo', method: 'POST', data: body, anonymous: true });
    assert(response.responseText === '流正文 中文 😀' && !body.locked, '流正文或锁释放错误');
    let cancelled = false;
    const pendingBody = new ReadableStream({ cancel() { cancelled = true; } });
    const task = GM.xmlHttpRequest({ url: root + 'echo', method: 'POST', data: pendingBody, anonymous: true });
    const settled = task.catch(() => {});
    await new Promise(resolve => setTimeout(resolve, 20));
    task.abort(); await settled;
    await new Promise(resolve => setTimeout(resolve, 20));
    assert(cancelled && !pendingBody.locked, '取消请求没有释放正文流');
  });
  if (heavy) {
  await check('download_capacity', () => {
    let loaded = 0, ended = 0;
    return downloadWithProgress({ url: root + 'large-download', name: downloadPrefix + '-capacity.bin', anonymous: true,
      onload() { loaded++; }, onloadend() { ended++; } }, async result => {
      assert(loaded === 1 && ended === 1, '大文件完成回调未恰好执行一次');
      assert(result.loaded === 33 * 1024 * 1024 + 1 && result.url.startsWith('content://'), '大文件未完整保存');
      assert(result.response instanceof Blob && result.response.size === result.loaded, '大下载未返回完整 Blob');
      const tail = new Uint8Array(await result.response.slice(-3).arrayBuffer());
      for (let i = 0; i < tail.length; i++) assert(tail[i] === (((result.loaded - 3 + i) * 31 + 7) & 255), '下载 Blob 尾部不完整');
    });
  }, 125000);
  }
  await check('download_blob', async () => {
    const bytes = new Uint8Array(300 * 1024);
    for (let i = 0; i < bytes.length; i++) bytes[i] = (i * 31 + 7) & 255;
    let ended = 0, progress = 0;
    const result = await GM.download({ url: new Blob([bytes]), name: downloadPrefix + '-direct.bin',
      onprogress(event) { progress = event.loaded; }, onloadend() { ended++; } });
    assert(result.loaded === bytes.length && progress === bytes.length && ended === 1, 'Blob 分块大小、进度或结束回调错误');
    assert(result.response instanceof Blob && result.response.size === bytes.length, '本地下载未返回 Blob');
    const objectUrl = URL.createObjectURL(new Blob(['网页 Blob 下载 😀'], { type: 'text/plain' }));
    try {
      await new Promise((resolve, reject) => {
        const handle = GM_download({ url: objectUrl, name: downloadPrefix + '-object.txt',
          onload: resolve, onerror: reject });
        assert(handle && typeof handle.abort === 'function', '传统下载没有返回取消句柄');
      });
    } finally { URL.revokeObjectURL(objectUrl); }
  }, 30000);
  await check('download_data', async () => {
    const result = await GM.download({ url: 'data:text/plain;charset=utf-8,' + encodeURIComponent('data 下载 中文 😀'),
      name: downloadPrefix + '-data.txt' });
    assert(result.loaded === new TextEncoder().encode('data 下载 中文 😀').length, 'data 下载字节数错误');
    assert(await result.response.text() === 'data 下载 中文 😀', 'data 下载响应内容错误');
  }, 30000);
  await check('download_http', async () => {
    const result = await GM.download({ url: root + 'json', name: downloadPrefix + '-http.json', anonymous: true });
    assert(result.status === 200 && result.url.startsWith('content://'), 'HTTP 下载没有发布文件');
    assert(result.readyState === 4 && result.response instanceof Blob && JSON.parse(await result.response.text()).ok,
      'HTTP 下载未返回响应 Blob');
  }, 30000);
  await check('download_abort', async () => {
    let aborted = 0, ended = 0;
    const task = GM.download({ url: root + 'slow', name: downloadPrefix + '-abort.bin', anonymous: true,
      onabort() { aborted++; }, onloadend() { ended++; } });
    const timer = setTimeout(() => task.abort(), 700);
    try { await task; throw new Error('取消的下载意外成功'); }
    catch (_) { assert(aborted === 1 && ended === 1, '下载取消没有正确交付结束回调'); }
    finally { clearTimeout(timer); }
    task.abort(); assert(aborted === 1 && ended === 1, '重复取消再次调用了回调');
  });
  if (__SAVE_PICKER__) {
    const choose = async (label, options) => {
      status.textContent = label;
      const button = document.createElement('button'); button.textContent = label;
      status.after(button);
      try { await bounded(new Promise(resolve => { button.onclick = resolve; }), 60000); }
      finally { button.remove(); }
      const task = GM.download({ ...options, saveAs: true });
      try { return await bounded(task, 120000); }
      finally { task.abort(); }
    };
    await check('download_saveas', async () => {
      let loaded = 0, ended = 0;
      const result = await choose('第一次：点击后选择位置并保存测试文件', {
        url: new Blob(['保存位置 中文 😀'], { type: 'text/plain' }), name: downloadPrefix + '-saveas.txt',
        onload() { loaded++; }, onloadend() { ended++; },
      });
      assert(result.url.startsWith('content://') && result.loaded === new TextEncoder().encode('保存位置 中文 😀').length,
        '没有收到已保存文件的信息');
      assert(loaded === 1 && ended === 1, '保存回调次数错误');
    }, 190000);
    await check('download_saveas_cancel', async () => {
      let aborted = 0, ended = 0, loaded = 0, failed = 0, cancelledByPicker = false;
      try {
        await choose('第二次：点击后在选择器中返回，取消保存', {
          url: 'data:text/plain,cancel', name: downloadPrefix + '-saveas-cancel.txt',
          onabort() { aborted++; }, onloadend() { ended++; }, onload() { loaded++; }, onerror() { failed++; },
        });
      } catch (error) { cancelledByPicker = error.details === '已取消保存'; }
      assert(cancelledByPicker && aborted === 1 && ended === 1 && loaded === 0 && failed === 0,
        '取消选择未拒绝 Promise、回调错误，或误点了保存');
    }, 190000);
  }
  await check('xhr_post', async () => {
    const response = await GM.xmlHttpRequest({ method: 'PATCH', url: root + 'echo', data: '正文 中文 😀', anonymous: true });
    assert(response.status === 200 && response.responseText === '正文 中文 😀', 'PATCH 正文回传错误');
  });
  await check('xhr_legacy', () => new Promise((resolve, reject) => {
    GM_xmlhttpRequest({ url: root + 'json', anonymous: true, onload(response) {
      try { assert(response.status === 200 && JSON.parse(response.responseText).ok, '传统回调结果错误'); resolve(); }
      catch (error) { reject(error); }
    }, onerror: reject, ontimeout: reject });
  }));
  await check('xhr_options', async () => {
    let error, loaded = false;
    const invalid = GM_xmlhttpRequest({ onerror(value) { error = value; } });
    assert(invalid === undefined && error instanceof Error, '初始化错误未交给 onerror');
    const options = { url: root + 'json', responseType: 'json', anonymous: true, onload() { loaded = true; } };
    const pending = GM.xmlHttpRequest(options);
    options.onload = () => { loaded = false; }; options.responseType = 'text';
    const response = await pending;
    assert(loaded && response.response.ok, '调用后修改参数影响了正在执行的请求');
    assert(Object.getOwnPropertyDescriptor(response, 'response').writable, '响应读取后未转为普通属性');
    response.response = 'changed'; assert(response.response === 'changed', '响应属性不可修改');
  });
  await check('xhr_document', async () => {
    const xml = await GM.xmlHttpRequest({ url: root + 'xml', anonymous: true });
    assert(typeof xml.response === 'string' && xml.response === xml.responseText, '默认响应文本错误');
    assert(xml.responseXML instanceof Document && xml.responseXML.contentType === 'application/xml', '默认 XML 响应未解析');
    assert(xml.responseXML.querySelector('value').textContent === '中文' && xml.responseXML === xml.responseXML, 'XML 内容或缓存错误');
    const html = await GM.xmlHttpRequest({ url: root + 'xml', responseType: 'document', anonymous: true });
    assert(html.response instanceof Document && html.response === html.responseXML && html.response.contentType === 'text/html', 'document 响应与暴力猴不一致');
    const invalid = await GM.xmlHttpRequest({ url: root + 'invalid-json', responseType: 'json', anonymous: true });
    assert(invalid.status === 200 && invalid.response === null, '无效 JSON 不应变成网络失败');
  });
  await check('xhr_error', async () => {
    const response = await GM.xmlHttpRequest({ url: root + 'missing', anonymous: true });
    assert(response.status === 404, 'HTTP 404 应通过 onload/resolve 返回');
  });
  await check('xhr_abort', async () => {
    let aborted = false;
    const request = GM.xmlHttpRequest({ url: root + 'slow', anonymous: true, onabort() { aborted = true; } });
    const timer = setTimeout(() => request.abort(), 700);
    try { await request; throw new Error('取消的请求意外成功'); }
    catch (error) { assert(aborted, '取消未触发 onabort'); }
    finally { clearTimeout(timer); }
  });
  }
  if (hasGroup('lifecycle')) {
    await check('urlchange', async () => {
      assert(window.onurlchange === null, 'urlchange 未启用');
      let change;
      const listener = event => { change = event; }; window.addEventListener('urlchange', listener);
      try {
        history.replaceState(null, '', '#selftest');
        for (let i = 0; i < 35 && !change; i++) await wait(100);
        assert(change && change.url.endsWith('#selftest') && !change.oldUrl.endsWith('#selftest'), '同文档导航事件错误');
      } finally { window.removeEventListener('urlchange', listener); }
    });
    if (!hasGroup('storage_net')) {
      await GM.saveTab({ marker: 'selftest' });
      await GM.setValues({ nan: NaN, positive: Infinity, negative: -Infinity });
    }
    await GM.setValue('persist', { text: '跨文档保留' });
  }
  if (hasGroup('frames')) {
    await check('iframe_churn', async () => {
      const base = root.replace('127.0.0.1', 'localhost');
      const created = [];
      for (let i = 0; i < 8; i++) {
        const frame = document.createElement('iframe');
        frame.src = base + 'frame?case=churn&i=' + i;
        document.body.appendChild(frame);
        created.push(frame);
        await wait(20);
        if (created.length > 2) created.shift().remove();
      }
      await wait(60);
      while (created.length) created.shift().remove();
      await wait(80);
      const probe = 'churn_' + Date.now();
      await GM.setValue('__churnProbe', probe);
      assert(await GM.getValue('__churnProbe') === probe, '短命跨源 iframe 压测后主连接通信中断');
    }, 15000);
    await frameStage({ bounded, wait });
  }
  if (hasGroup('storage_net')) await browserCheck({ ...browserOptions, phase: 'leave' });
  const needsPhase2 = hasGroup('frames') || hasGroup('lifecycle') || (hasGroup('storage_net') && (heavy || __SYSTEM__));
  if (!needsPhase2) {
    finish();
    return;
  }
  status.textContent = '正在自动刷新，验证存储和标签页数据…';
  location.replace(root + 'suite?phase=2');
})().catch(error => {
  const status = document.getElementById('status');
  if (status) status.textContent = '测试中断：' + (error.message || error.error || String(error));
  throw error;
});
