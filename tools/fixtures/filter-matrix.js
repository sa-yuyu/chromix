(() => {
  const here = new URL(location.href);
  const role = here.searchParams.get('case');
  const id = here.pathname.split('/')[1];
  const doc = crypto.randomUUID();
  const initial = window.cxMark || 0;
  const early = window['cxEarly'+id] === true;
  const excepted = window['cxExcept'+id] === true;
  const path = name => new URL(role+'/'+name, here);
  const send = data => fetch(path('result'), {method:'POST', body:JSON.stringify({doc, ...data})});
  const request = name => new Promise(resolve => {
    const el = document.createElement('script');
    el.onload = el.onerror = event => resolve([event.type,window['cx'+name] || 0]);
    el.src = path(name+'.js');
    document.head.append(el);
  });
  const query = async name => {
    const response = await fetch(path(name+'?track=1&keep=2'));
    return response.json();
  };
  const workerQuery = async () => {
    const worker = new Worker(path('query-worker.js'));
    let timeout;
    try {
      return await new Promise(resolve => {
        timeout = setTimeout(() => resolve('timeout'), 6000);
        worker.onerror = () => resolve('error');
        worker.onmessage = event => resolve(event.data);
        worker.postMessage('start');
      });
    } finally {
      clearTimeout(timeout);
      worker.terminate();
    }
  };
  const children = {top:['same','cross'],cross:['nested']};
  const childDocs = {};
  addEventListener('message', event => {
    const child = event.data?.role;
    if (!(children[role] || []).includes(child)) return;
    const frame = document.getElementById(child);
    if (frame && event.source === frame.contentWindow && event.origin === new URL(frame.src).origin)
      childDocs[child] = event.data.doc;
  });
  addEventListener('DOMContentLoaded', async () => {
    if (role !== 'top') parent.postMessage({role, doc}, location.protocol+'//'+
      (role === 'nested' ? 'localhost' : '127.0.0.1')+':'+location.port);
    for (const child of children[role] || []) {
      const url = new URL(here);
      url.searchParams.set('case', child);
      url.hostname = child === 'cross' ? 'localhost' : '127.0.0.1';
      const el = document.createElement('iframe');
      el.id = child;
      el.src = url.href;
      document.body.append(el);
    }
    const dynamic = document.createElement('div');
    dynamic.className = 'cxDynamic'+id;
    dynamic.textContent = 'late';
    document.body.append(dynamic);
    const [control, blocked, allow, rewrite] = await Promise.all([
      request('control'),request('blocked'),request('allow'),query('rewrite')]);
    const worker = role === 'top' || here.searchParams.has('workers') ? await workerQuery() : null;
    const hidden = node => getComputedStyle(node).display === 'none';
    const elements = () => [hidden(document.getElementById('static')),hidden(dynamic),hidden(document.getElementById('keep'))];
    const start = performance.now();
    while (performance.now()-start < 4500) {
      if ((children[role] || []).every(key => childDocs[key]) && performance.now()-start > 700 &&
          (!early || elements().slice(0,2).every(Boolean))) break;
      await new Promise(resolve => setTimeout(resolve,80));
    }
    await send({role, childDocs, initial, runs:window.cxMark||0, early, excepted,
                control, blocked, allow, rewrite, worker, elements:elements()});
  }, {once:true});
})();
