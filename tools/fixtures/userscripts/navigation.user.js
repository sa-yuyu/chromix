// @noframes
// @run-at document-end
// @inject-into content
// @grant GM.getValue
// @grant GM.getValues
// @grant GM.setValue
// @grant GM.setValues
// @grant GM.getTab
// @grant GM.saveTab
// @grant window.onurlchange
// ==/UserScript==
(async () => {
  'use strict';
__CHECK__
  const data = document.documentElement.dataset;
  const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
  if (location.pathname.endsWith('/navigation')) {
    await check('inject', async () => {
      const stamp = performance.timeOrigin;
      await GM.setValues({stamp, persist:{text:'跨文档保留'}, nan:NaN,positive:Infinity,negative:-Infinity});
      await GM.saveTab({marker:'selftest'});
      assert(await GM.getValue('stamp') === stamp, 'native round trip');
    });
    await check('urlchange', async () => {
      assert(window.onurlchange === null, 'urlchange 未启用');
      let change, count = 0;
      const listener = event => { change = event; count++; }; window.addEventListener('urlchange', listener);
      try {
        history.replaceState(null, '', '#selftest');
        for (let i = 0; i < 35 && !change; i++) await wait(100);
        assert(count === 1 && change.url === change.newURL && change.oldUrl === change.oldURL, '导航重复或字段不一致');
        assert(change && change.url.endsWith('#selftest') && !change.oldUrl.endsWith('#selftest'), '同文档导航事件错误');
      } finally { window.removeEventListener('urlchange', listener); }
    });
  } else {
    await check('reload', async () => {
      assert((await GM.getValue('persist')).text === '跨文档保留', 'storage');
      assert((await GM.getTab()).marker === 'selftest', 'tab');
      const v = await GM.getValues(['nan', 'positive', 'negative']);
      assert(Number.isNaN(v.nan) && v.positive === Infinity && v.negative === -Infinity, 'numbers');
    });
  }
  data.complete = 'yes';
})();
