// @noframes
// @inject-into content
// @run-at document-end
// @grant GM_addElement
// @grant GM_addStyle
// ==/UserScript==
(async () => {
  const load = (tag, attrs) => new Promise(resolve => {
    const element = GM_addElement(document.head, tag, attrs);
    element.onload = () => resolve(true);
    element.onerror = () => resolve(false);
  });
  const script = await load('script', {src:new URL('allowed.js',location.href).href});
  const style = await load('link', {rel:'stylesheet',href:new URL('allowed.css',location.href).href});
  const marker = document.getElementById('marker');
  const node = GM_addStyle('#marker {border-left-width:13px;border-left-style:solid}');
  const result = {script, style, executed:marker.dataset.executed === 'yes',
    applied:getComputedStyle(marker).color === 'rgb(12, 34, 56)',
    denied:!document.documentElement.dataset.inline && getComputedStyle(marker).fontSize !== '71px',
    attached:node.isConnected, inlineStyle:getComputedStyle(marker).borderLeftWidth === '13px'};
  await fetch(new URL('result',location.href), {method:'POST',body:JSON.stringify(result)});
})();
