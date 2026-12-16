// @noframes
// @inject-into content
// @run-at document-end
// @grant GM.getValue
// @grant GM.setValue
// ==/UserScript==
(async () => {
  const settled = () => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  const first = role === 'a';
  const trace = phase => fetch(new URL('trace/'+role, location.href), {
    method:'POST', body:JSON.stringify({phase})
  });
  const step = async (stage, restored) => {
    if (restored) await trace('entered');
    const old = await GM.getValue(role, 'none');
    if (restored) await trace('read');
    await GM.setValue(role, stage);
    if (restored) await trace('written');
    await report(stage, {old, restored, value:await GM.getValue(role)});
  };
  window.addEventListener('pageshow', async event => {
    if (!event.persisted) return;
    await step(first ? 'back' : 'forward', true);
    if (first) { await settled(); history.forward(); }
  });
  // document-end may already be past the initial pageshow on a short document.
  if (document.readyState !== 'complete') {
    await new Promise(resolve => window.addEventListener('load', resolve, {once:true}));
  }
  await step(role, false);
  await settled();
  if (first) {
    const dest = new URL('b', location.href);
    dest.hostname = 'localhost';
    location.assign(dest.href);
  } else history.back();
})();
