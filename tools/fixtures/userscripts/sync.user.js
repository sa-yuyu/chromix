// @noframes
// @inject-into content
// @run-at document-end
// @grant GM_addValueChangeListener
// @grant GM.getValue
// @grant GM.setValue
// @grant GM.setValues
// @grant GM.openInTab
// ==/UserScript==
(async () => {
  const first = role === 'a';
  const changes = [];
  let resolve;
  const received = new Promise(done => { resolve = done; });
  GM_addValueChangeListener('shared', (key, before, after, remote) => {
    changes.push([before ?? null, after, remote]);
    if (remote) resolve();
  });
  if (first) {
    GM.openInTab(new URL('b', location.href).href, {active:false});
    await received;
    const value = await GM.getValue('shared');
    if (await GM.getValue('recovered') !== 2) throw new Error('reader missed successful write');
    await GM.setValue('shared', 'ack');
    await report('reader', {value, changes});
  } else {
    // Reject the entire first batch, including its valid key, then commit a second write.
    const bad = GM.setValues({ recovered: 1, ['x'.repeat(1025)]: 0 }).then(() => false, () => true);
    const good = GM.setValue('recovered', 2);
    if (!await bad) throw new Error('oversize key accepted');
    await good;
    if (await GM.getValue('recovered') !== 2) throw new Error('stale write correction');
    await GM.setValue('shared', 'ping');
    await received;
    await report('writer', {value:await GM.getValue('shared'), changes});
  }
})();
