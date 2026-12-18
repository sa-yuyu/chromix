// @noframes
// @inject-into content
// @run-at document-end
// @grant GM.download
// @connect 127.0.0.1
// ==/UserScript==
(async () => {
  const [,id,kind] = location.pathname.split('/');
  const events = [];
  let end, settled = false;
  const finished = new Promise(resolve => { end = resolve; });
  const task = GM.download({name:'cx-'+id+'-test.bin',url:new URL('slow',location.href).href,
      anonymous:true, timeout:kind === 'timeout' ? 1500 : 30000,
      ontimeout(){events.push('timeout');}, onerror(){events.push('error');},
      onabort(){events.push('abort');}, onload(){events.push('load');},
      onloadend(){events.push('end');end();}});
  task.then(() => { settled = true; }, () => { settled = true; });
  await finished;
  await Promise.resolve();
  if (kind === 'timeout') {
    await fetch(new URL('result',location.href), {method:'POST',body:JSON.stringify({events,settled})});
  }
})();
