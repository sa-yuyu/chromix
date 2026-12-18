document.documentElement?.setAttribute('data-probe-ready','1');
document.addEventListener('chromix-probe', e => {
  const key = e.detail;
  const start = performance.now();
  const respond = (part,ok) => document.dispatchEvent(new CustomEvent('chromix-reply', {
    detail:JSON.stringify({part,key,ok,ms:Math.round(performance.now()-start)})
  }));
  (async () => {
    try {
      const url = new URL('echo?probe='+key,location.href).href;
      const result = await GM.xmlHttpRequest({url,anonymous:true,timeout:3000});
      respond('xhr',result.status === 200 && result.responseText === key);
    } catch (_) { respond('xhr',false); }
  })();
  // Only one writer per document. Delayed replies cannot be overwritten by a later probe.
  if (key.startsWith('initial-')) {
    (async () => {
      try {
        await GM.setValue(key, {key});
        respond('value',(await GM.getValue(key)).key === key);
      } catch (_) { respond('value',false); }
    })();
  }
});
