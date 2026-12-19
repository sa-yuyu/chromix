// @grant GM_addElement
// @grant GM_addStyle
// @grant GM_futureSelfTestApi
// @grant GM.futureSelfTestApi
// @noframes
// @inject-into content
// @run-at document-end
// @version 1
// @description The closing line is // ==/UserScript==
// @downloadURL https://example.test/storage.user.js
// @updateURL none
// @require data:application/javascript,const%20selftestDependency%20%3D%2042%3B
// @resource inline data:text/plain;charset=utf-8,%E4%B8%AD%E6%96%87+ok%20%F0%9F%98%80
// @resource bytes data:application/octet-stream;base64,AAH/
// @grant GM_getValue
// @grant GM_setValue
// @grant GM_deleteValue
// @grant GM_listValues
// @grant GM_addValueChangeListener
// @grant GM_removeValueChangeListener
// @grant GM_getResourceText
// @grant GM_getResourceURL
// @grant GM_getTab
// @grant GM.getValue
// @grant GM.setValue
// @grant GM.deleteValue
// @grant GM.getValues
// @grant GM.setValues
// @grant GM.deleteValues
// @grant GM.listValues
// @grant GM.getResourceUrl
// @grant GM.saveTab
// @grant GM.getTabs
// ==/UserScript==
(async () => {
__CHECK__
    await check('info', () => {
      assert(typeof GM_futureSelfTestApi === 'undefined' && typeof GM.futureSelfTestApi === 'undefined', '未知授权不应阻止运行或暴露接口');
      assert(GM.info === GM_info && GM_info.scriptHandler === 'chromix' && GM_info.downloadMode === 'native', '管理器信息错误');
      assert(!['scriptSource','sandboxMode','scriptLastModified','scriptUpdateURL'].some(k => k in GM_info), '额外的宿主字段');
      const meta = GM_info.script, options = meta.options;
      assert(meta.downloadURL === 'https://example.test/storage.user.js' && !('match' in meta)
        && Array.isArray(meta.matches) && !('run-at' in meta), '元数据或匹配规则错误');
      assert(meta.updateURL === 'none' && options.check_for_updates === true && GM_info.scriptWillUpdate === true
        && options.run_at === null
        && options.inject_into === null && options.noframes === null && options.override.merge_matches
        && Array.isArray(options.override.use_matches) && Array.isArray(options.tags), '脚本选项错误');
      assert(GM_info.scriptMetaStr.includes('// @downloadURL ' + meta.downloadURL)
        && GM_info.scriptMetaStr.endsWith('\n// ==/UserScript=='), '元数据被说明中的结束标记截断');
      assert(GM_info.isIncognito === false && GM_info.script.injectInto === 'content', '普通标签或注入声明错误');
      assert(typeof GM.getResourceURL === 'undefined' && typeof GM_getResourceUrl === 'undefined'
        && typeof GM.getResourceText === 'undefined', '未授权的资源别名不应出现');
      assert(GM_info.platform.os === 'android' && !!GM_info.platform.browserVersion, '缺少宿主信息');
      assert(GM_info.injectInto === 'content' && !Object.isFrozen(GM_info.script.grant) && !('grants' in GM_info.script), '运行环境或元数据错误');
      assert(GM_info.userAgent === navigator.userAgent && GM_info.uuid, 'UA 或脚本标识错误');
    });
    await check('dom', async () => {
      const host = document.createElement('div');
      const shadow = host.attachShadow({ mode: 'open' });
      const child = GM_addElement(shadow, 'span', { textContent: '<b>text</b>', 'data-n': 7 });
      assert(await child === child && child.then === undefined && child.parentNode === shadow && !child.isConnected,
        'ShadowRoot 挂载或一次性 then 错误');
      assert(child.textContent === '<b>text</b>' && !child.children.length && child.dataset.n === '7', '属性或文本设置错误');
      let invalid = false;
      try { GM_addElement(shadow, 'bad tag'); } catch (_) { invalid = true; }
      assert(invalid && GM_addElement(null) === null && shadow.childNodes.length === 1, '非法标签或假值首参错误');
      const style = GM_addStyle('#selftest-element { color: rgb(17, 34, 51); }');
      const otherStyle = GM_addStyle('');
      const node = GM_addElement(document.body, 'div', { id: 'selftest-element', textContent: 'DOM 测试' });
      assert(node instanceof Element && await node === node && style instanceof Element, 'DOM 返回值错误');
      assert(style.id && otherStyle.id && style.id !== otherStyle.id, '样式 ID 缺失或重复');
      assert(await style === style && !Object.hasOwn(style, 'then'), '样式 thenable 未正确解除');
      assert(getComputedStyle(node).color === 'rgb(17, 34, 51)', '样式没有生效'); node.remove(); style.remove(); otherStyle.remove();
    });
  await check('storage', async () => {
    GM_setValue('legacy', { text: '中文', items: [1, true] });
    assert(GM_getValue('legacy').text === '中文', '传统读写错误');
    await GM.setValue('modern', { nested: ['值', 42] });
    const value = await GM.getValue('modern'); value.nested[0] = 'changed';
    assert((await GM.getValue('modern')).nested[0] === '值', '存储未复制');
    GM_setValue('reset', 7);
    const resets = [];
    const resetId = GM_addValueChangeListener('reset', (_, before, after, remote) => resets.push([before, after, remote]));
    try {
      await GM.setValue('reset', undefined);
      await GM.setValues({reset: undefined, nullable: null, nested: {a: undefined, b: [undefined]}});
      assert(GM_getValue('reset', 1) === 1
        && !Object.hasOwn(await GM.getValues(['reset']), 'reset')
        && (await GM.getValues({reset: 1})).reset === 1, 'undefined 未恢复缺省值');
      assert(resets.length === 2 && resets[1][2] === true && resets[1][0] === undefined && resets[1][1] === undefined && resets[0][0] === 7 && resets[0][1] === undefined && resets[0][2] === false,
        '清除配置的通知错误');
      assert(GM_getValue('nullable', 1) === null && JSON.stringify(GM_getValue('nested')) === '{"b":[null]}',
        'null 或嵌套对象编码错误');
    } finally { GM_removeValueChangeListener(resetId); }
    const cycle = {};
    cycle.self = cycle;
    let rejected;
    try { GM.setValues({ legacy: 5, cycle }); } catch (error) { rejected = error.name; }
    assert(rejected === 'Error' && GM_getValue('legacy') === 5, '批量序列化失败时的本地值或异常错误');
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
    const echoes = [];
    const watch = GM_addValueChangeListener('encoded', (_, old, value, remote) => echoes.push(remote));
    try {
      for (const value of ['https://example.test/', 0.00001, { path: 'a/b' }]) {
        echoes.length = 0;
        await GM.setValue('encoded', value);
        await GM.setValue('encoded', value);
        assert(echoes.length === 1 && echoes[0] === false, '存储编码变化不应触发额外通知');
      }
    } finally { GM_removeValueChangeListener(watch); }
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
    for (const read of [() => GM_getResourceText('inline'), () => GM_getResourceURL('inline', true)]) {
      let error;
      try { read(); } catch (e) { error = e.name; }
      assert(error === 'InvalidCharacterError', '内嵌资源应按 Base64 解码');
    }
    const inline = GM_getResourceURL('inline');
    assert(inline.startsWith('data:') && await GM.getResourceUrl('inline', false) === inline, '资源 URL 错误');
    const url = GM_getResourceURL('bytes', true);
    assert(url.startsWith('blob:') && await GM.getResourceUrl('bytes', true) === url, 'blob URL 未缓存');
    const blob = await (await fetch(url)).blob();
    assert(blob.type === 'data:application/octet-stream;base64', '内嵌资源的 Blob 类型错误');
    const bytes = [...new Uint8Array(await blob.arrayBuffer())];
    assert(JSON.stringify(bytes) === '[0,1,255]', '二进制资源内容错误');
    assert(GM_getResourceText('missing') === undefined, '未知资源应返回 undefined');
  });
  await check('grant_isolation', () => {
    const grants = GM_info.script.grant;
    grants.push('GM.download');
    assert(!GM.download && !GM.getTabs && !GM.saveTab && typeof GM_getTab === 'undefined', '元数据不可扩大授权');
  });
  document.documentElement.dataset.complete = 'yes';
})();
