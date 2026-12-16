// @run-at document-start
// @inject-into content
// @grant GM.setValue
// @grant GM.getValue
// ==/UserScript==
(() => {
  const key = location.pathname.split('/').pop();
  const early = document.readyState === 'loading' && !document.documentElement?.dataset.siteRan;
  const stamp = String(performance.timeOrigin) + Math.random();
  document.addEventListener('DOMContentLoaded', async () => {
    await GM.setValue(key, stamp);
    const ok = (await GM.getValue(key)) === stamp && early && GM_info.injectInto === 'content';
    const data = document.documentElement.dataset;
    const rows = JSON.parse(data.reports || '[]');
    rows.push({id:'iframe_' + key, realm:GM_info.injectInto, ok});
    data.reports = JSON.stringify(rows);
  }, {once:true});
})();
