// @run-at document-__PHASE__
// @grant none
// ==/UserScript==
(() => {
  const data = document.documentElement.dataset;
  const events = JSON.parse(data.cxEvents || '[]');
  events.push({phase:'__PHASE__', page:window.__cxPageFlag === true, ms:performance.now(),
    realm:typeof GM_info === 'object' ? GM_info.injectInto : '',
    unprivileged:typeof GM_info === 'object' && GM_info.scriptHandler === 'chromix' &&
      typeof GM_getValue === 'undefined' && typeof GM_xmlhttpRequest === 'undefined' &&
      typeof GM === 'object' && GM.info === GM_info && !GM.getValue && !GM.xmlHttpRequest &&
      typeof unsafeWindow === 'undefined',
    state:document.readyState, body:!!document.body, key:location.pathname.split('/').pop()});
  data.cxEvents = JSON.stringify(events);
})();
