// @noframes
// @run-at document-end
// @inject-into content
// @grant GM.openInTab
// @grant GM_openInTab
// ==/UserScript==
(async () => {
__CHECK__
  await check('tabs_lifecycle', async () => {
    const until = async condition => {
      for (let i=0; i<160; i++) {
        if (condition()) return;
        await new Promise(resolve => setTimeout(resolve, 50));
      }
      throw new Error('tab timeout');
    };
    let first, second, count = 0;
    try {
      let rejected = false;
      try { GM.openInTab('modern', { pinned: true }); } catch (_) { rejected = true; }
      assert(rejected, 'pinned must fail before opening');
      first = GM.openInTab(new URL('modern', location.href).href, {active:false, insert:false, setParent:false});
      assert(first && !first.closed && typeof first.close === 'function', 'open');
      first.onclose = () => count++;
      await until(() => document.documentElement.dataset.observed === 'modern');
      first.close(); first.close();
      await until(() => first.closed && count === 1);
      first.close();
      assert(count === 1 && first.closed, 'duplicate close after confirmation');
      second = GM_openInTab(new URL('legacy', location.href).href, true);
      second.onclose = () => count++;
      await until(() => second.closed && count === 2);
      assert(first.closed && second.closed && count === 2, 'close');
    } finally {
      if (first && !first.closed) first.close();
      if (second && !second.closed) second.close();
    }
  });
  document.documentElement.dataset.complete = 'yes';
})();
