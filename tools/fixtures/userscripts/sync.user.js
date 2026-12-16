// @noframes
// @inject-into content
// @run-at document-end
// @grant GM_addValueChangeListener
// @grant GM.getValue
// @grant GM.setValue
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
    await GM.setValue('shared', 'ack');
    await report('reader', {value, changes});
  } else {
    await GM.setValue('shared', 'ping');
    await received;
    await report('writer', {value:await GM.getValue('shared'), changes});
  }
})();
