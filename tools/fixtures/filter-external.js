(() => {
  const [, id, mode, role] = location.pathname.split('/');
  const doc = crypto.randomUUID();
  const popupFirst = window.cxPopupRuns || 0;
  const early = window['cxEarly'+id] === true;
  const send = data => fetch('report', {method:'POST', body:JSON.stringify({role,doc,early,...data})});
  const script = (stage, name) => new Promise(resolve => {
    const el = document.createElement('script');
    el.onload = el.onerror = e => resolve([e.type,window[stage+name] || 0]);
    el.src = stage+'/'+name+'.js';
    document.head.append(el);
  });
  async function worker(type, script = 'shared.js', key = 2) {
    if (type === 'shared' && !window.SharedWorker) return 'unsupported';
    const channel = new MessageChannel();
    let reg, port;
    try {
      const result = new Promise(resolve => {
        channel.port1.onmessage = event => resolve(event.data);
      });
      if (type === 'shared') {
        port = new SharedWorker(script).port;
        port.postMessage(key,[channel.port2]);
      } else {
        reg = await navigator.serviceWorker.register('service.js');
        const active = reg.installing || reg.waiting || reg.active;
        if (active.state !== 'activated') await new Promise(resolve => {
          active.onstatechange = () => { if (active.state === 'activated') resolve(); };
        });
        active.postMessage('query',[channel.port2]);
      }
      return await Promise.race([result,new Promise(resolve => setTimeout(()=>resolve('timeout'),5000))]);
    } finally {
      channel.port1.close();
      if (port) port.close();
      if (reg && !await reg.unregister()) throw Error('unregister');
    }
  }
  async function probe(event) {
    const stage = role+(event.persisted ? 'back' : 'first');
    const pair = await Promise.all(['control','blocked'].map(name=>script(stage,name)));
    const data = {stage,pair,opener:!!window.opener};
    if (mode === 'renew') {
      if (!window.SharedWorker) return send({...data,worker:'unsupported'});
      const before = await worker('shared');
      await send({...data,worker:before.query,imports:before.imports});
      const after = await worker('shared', 'fresh.js', 4);
      data.worker = after.query ?? after;
      data.imports = after.imports;
      data.stage = 'arestored';
    }
    if (mode === 'popup') data.runs = [popupFirst,window.cxPopupRuns || 0];
    if (mode === 'shared') {
      const result = await worker(mode);
      data.worker = result.query ?? result;
      data.imports = result.imports;
    }
    if (mode === 'service') data.worker = await worker(mode);
    if (mode === 'scriptlets') {
      const key = 'cxRemove'+id;
      const obj = JSON.parse(JSON.stringify({[key]:1,keep:2}));
      let aborted = false;
      try { void window['cxAbort'+id]; } catch (e) { aborted = e instanceof ReferenceError; }
      data.effects = [!(key in obj),obj.keep === 2,aborted];
    }
    if (mode === 'public') {
      data.external = [];
      for (const suffix of ['control','deny','after']) {
        const url = 'https://raw.githubusercontent.com/sa-yuyu/chromix/main/README.md?cx='+id+'-'+suffix;
        try {
          const reply = await fetch(url, {mode:'cors',credentials:'omit',cache:'no-store',
            referrerPolicy:'no-referrer',redirect:'error',signal:AbortSignal.timeout(9000)});
          data.external.push(reply.status);
        } catch (e) { data.external.push(e.name); }
      }
    }
    await send(data);
    if (mode === 'history' && !event.persisted) {
      if (role === 'a') location.assign(location.href.replace('127.0.0.1','localhost').slice(0,-1)+'b');
      else history.back();
    }
  }
  addEventListener('pageshow', e => probe(e).catch(() => send({failed:true})));
})();
