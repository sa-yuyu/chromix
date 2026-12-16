// @run-at document-start
// @inject-into content
// @grant GM_addStyle
// @grant GM_addElement
// @grant GM.setValue
// @grant GM.getValue
// ==/UserScript==
(() => {
  const key = location.pathname.split('/').pop();
  const early = document.readyState === 'loading' && !document.documentElement?.dataset.siteRan;
  const rooted = !!document.documentElement;
  const style = GM_addStyle('#cx-frame { color: rgb(17, 34, 51); }');
  const node = GM_addElement('span', { id: 'cx-frame', hidden: true });
  const stamp = String(performance.timeOrigin) + Math.random();
  document.addEventListener('DOMContentLoaded', async () => {
    await GM.setValue(key, stamp);
    const ok = (await GM.getValue(key)) === stamp && early && GM_info.injectInto === 'content'
      && style.isConnected && node.isConnected && document.querySelectorAll('#cx-frame').length === 1
      && getComputedStyle(node).color === 'rgb(17, 34, 51)';
    const data = document.documentElement.dataset;
    const rows = JSON.parse(data.reports || '[]');
    rows.push({id:'iframe_' + key, realm:GM_info.injectInto, rooted, ok});
    data.reports = JSON.stringify(rows);
  }, {once:true});
})();
