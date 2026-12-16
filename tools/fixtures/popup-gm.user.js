// @run-at document-idle
// @noframes
// @grant GM.setValue
// @grant GM.getValue
// @grant GM.saveTab
// @grant GM.getTab
// @grant GM.xmlHttpRequest
// @connect 127.0.0.1
// ==/UserScript==
(async () => {
  const key = location.pathname.split('/').pop();
  const result = {key, storage:false, tab:false, xhr:false, realm:GM_info.injectInto,
    page:document.defaultView.__cxPageFlag === true, pageBuiltin:JSON.parse.__cxPopupMarker === key};
  try {
    if (key === 'first') {
      await GM.setValue('visit', key);
      await GM.saveTab({visit:key});
    }
    result.storage = await GM.getValue('visit', '') === 'first';
    result.tab = (await GM.getTab()).visit === 'first';
    const url = new URL('../echo/' + key, location.href).href;
    const reply = await GM.xmlHttpRequest({url, anonymous:true, timeout:2000});
    result.xhr = reply.status === 200 && reply.responseText === key;
  } finally {
    const data = document.documentElement.dataset;
    const records = JSON.parse(data.cxGm || '[]');
    records.push(result);
    data.cxGm = JSON.stringify(records);
  }
})();
