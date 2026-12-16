// @noframes
// @inject-into content
// @run-at document-end
// @grant GM.getValue
// @grant GM.setValue
// ==/UserScript==
(async () => {
  const old = await GM.getValue('saved', 'none');
  await GM.setValue('saved', role);
  await report(role, {old, value:await GM.getValue('saved')});
})();
