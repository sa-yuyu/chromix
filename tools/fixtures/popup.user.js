// @run-at document-__PHASE__
// @grant none
// ==/UserScript==
(() => {
  const data = document.documentElement.dataset;
  const events = JSON.parse(data.cxEvents || '[]');
  events.push({phase:'__PHASE__', page:window.__cxPageFlag === true, ms:performance.now(),
    state:document.readyState, body:!!document.body, key:location.pathname.split('/').pop()});
  data.cxEvents = JSON.stringify(events);
})();
