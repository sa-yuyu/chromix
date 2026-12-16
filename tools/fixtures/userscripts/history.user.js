// @noframes
// @run-at document-end
// @inject-into content
// @grant GM.getValue
// @grant GM.setValue
// @grant GM.saveTab
// @grant GM.getTab
// ==/UserScript==
(async () => {
__CHECK__
  const doc = performance.timeOrigin;
  if (await GM.getValue('history', false)) {
    document.documentElement.dataset.complete = 'miss';
    return;
  }
  window.addEventListener('pageshow', async event => {
    if (!event.persisted) return;
    await check('bfcache', async () => {
      assert(await GM.getValue('history') === doc, 'same document');
      assert((await GM.getTab()).marker === 'selftest', 'tab');
      await GM.setValue('restored', doc);
      assert(await GM.getValue('restored') === doc, 'restored native communication');
    });
    document.documentElement.dataset.complete = 'yes';
  });
  await GM.saveTab({marker:'selftest'});
  await GM.setValue('history', doc);
  location.assign('away');
})();
