document.documentElement?.setAttribute('data-probe-ready','1');
document.addEventListener('chromix-probe', e => {
  const key = e.detail;
  const start = performance.now();
  const respond = (part,ok,outcome) => document.dispatchEvent(new CustomEvent('chromix-reply', {
    detail:JSON.stringify({part,key,ok,outcome,ms:Math.round(performance.now()-start)})
  }));
  // GM's Promise can stay pending on timeout or abort. Report exactly one terminal event.
  let finished = false;
  const finish = outcome => {
    if (finished) return;
    finished = true;
    respond('xhr',outcome === 'load',outcome);
  };
  (async () => {
    try {
      const url = new URL('echo?probe='+key,location.href).href;
      const result = await GM.xmlHttpRequest({url,anonymous:true,timeout:3000,
        ontimeout:() => finish('timeout'), onabort:() => finish('abort')});
      finish(result.status === 200 && result.responseText === key ? 'load' : 'mismatch');
    } catch (_) { finish('error'); }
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
