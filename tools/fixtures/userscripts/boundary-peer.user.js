// @noframes
// @inject-into content
// @run-at document-end
// @grant GM.download
// @connect 127.0.0.1
// ==/UserScript==
(() => {
  const peer = [];
  GM.download({
    name:'cx-'+location.pathname.split('/')[1]+'-peer.bin',
    url:new URL('peer',location.href).href, anonymous:true, timeout:30000,
    ontimeout(){peer.push('timeout');}, onerror(){peer.push('error');},
    onabort(){peer.push('abort');}, onload(){peer.push('load');},
    onloadend(){
      peer.push('end');
      fetch(new URL('result',location.href), {method:'POST',body:JSON.stringify({peer})});
    }
  }).catch(() => {});
})();
