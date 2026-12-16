// @noframes
// @inject-into content
// @run-at document-end
// @grant GM.getValue
// @grant GM.setValue
// ==/UserScript==
(async () => {
  const trace = phase => fetch('trace/'+role, {method:'POST', body:JSON.stringify({phase})});
  trace('entered');
  const old = await GM.getValue('saved', 'none');
  trace('read');
  await GM.setValue('saved', role);
  trace('written');
  await report(role, {old, value:await GM.getValue('saved')});
})();
