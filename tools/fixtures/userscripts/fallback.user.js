// @noframes
// @inject-into auto
// @run-at document-end
// @grant GM.getValue
// @grant GM_getValue
// @grant GM.setValues
// @grant GM.setValue
// ==/UserScript==
(async () => {
  const first = role === 'a';
  const realm = GM_info.injectInto;
  const data = document.documentElement.dataset;
  data.runs = String(Number(data.runs || 0) + 1);
  if (first) await GM.setValues({a: 'old', keep: true});
  else if (GM_getValue('a') !== 'checked' || GM_getValue('keep') !== true) throw Error('stale fallback');
  await GM.setValue(role, 'checked');
  const ok = await GM.getValue(role) === 'checked' && data.runs === '1' &&
    (first ? document.defaultView.siteMark === 39 : !!window.opener && document.defaultView.siteMark === undefined);
  await report(role, {realm, ok});
})();
