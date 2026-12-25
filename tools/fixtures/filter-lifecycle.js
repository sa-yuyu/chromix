(() => {
  const url = new URL(location.href);
  const id = url.pathname.split('/')[1];
  const role = url.searchParams.get('case');
  const phase = Number(url.searchParams.get('round') || 0);
  const root = new URL('/'+id+'/', url);
  const doc = crypto.randomUUID();
  const initial = window.cxProgramRuns || 0;
  const early = window['cxEarly'+id] === true;
  const excepted = window['cxExcept'+id] === undefined;
  const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
  const send = (kind, details) => fetch(new URL('report',root), {
    method:'POST', body:JSON.stringify({kind, role, phase, doc, ...details})
  });
  const make = (kind, round) => {
    const frame = document.createElement('iframe');
    const src = new URL(url);
    src.hostname = kind === 'cross' ? 'localhost' : '127.0.0.1';
    src.pathname = root.pathname+(round ? 'r'+round+'/' : '')+'scriptlet-frame';
    src.searchParams.set('case',kind);
    src.searchParams.set('round',round);
    frame.src = src.href;
    document.body.append(frame);
    return frame;
  };
  const report = () => send('document',{initial,early,excepted,final:window.cxProgramRuns || 0});
  const wait = async target => {
    const end = performance.now()+18000;
    while (performance.now()<end) {
      if (Number(await (await fetch(new URL('gate',root))).text())>=target) return;
      await sleep(75);
    }
    throw Error('gate');
  };
  addEventListener('DOMContentLoaded', async () => {
    if (role === 'cross') make('nested',phase);
    if (role !== 'top') {
      addEventListener('load',report,{once:true});
      return;
    }
    await report();
    await wait(1);
    for (let round=1; round<=2; round++) {
      const frames = [make('same',round),make('cross',round)];
      await wait(round*2);
      frames.forEach(f=>f.remove());
      await send('removed',{round});
      await wait(round*2+1);
    }
    const remote = new URL(root);
    remote.hostname = 'localhost';
    const frame = (path,i) => {
      const f = document.createElement('iframe');
      f.src = new URL(path+'?i='+i, remote).href;
      document.body.append(f);
      return f;
    };
    // An iframe load event alone can also mean that an error page loaded.
    const loaded = [];
    const pending = new Map();
    const onMessage = event => {
      if (event.origin !== remote.origin || event.data?.id !== id) return;
      const i = event.data.i;
      const entry = pending.get(i);
      if (!entry || entry.frame.contentWindow !== event.source) {
        void send('unexpected-load',{});
        return;
      }
      pending.delete(i);
      loaded.push(i);
      entry.frame.remove();
      entry.resolve();
    };
    addEventListener('message',onMessage);
    for (let i=0; i<8; i+=2) {
      await Promise.all([i,i+1].map(n => new Promise(resolve => {
        pending.set(n,{frame:frame('churn',n),resolve});
      })));
    }
    removeEventListener('message',onMessage);
    await send('loaded',{loaded});
    await wait(6);
    // The server holds both responses until Chrome confirms cancellation.
    for (let batch=0; batch<4; batch++) {
      const frames = [frame('cancel',batch*2),frame('cancel',batch*2+1)];
      await wait(7+batch);
      frames.forEach(f=>f.remove());
    }
    const result = await (await fetch(new URL('top/rewrite?track=1&keep=2',root))).text();
    await send('finish',{result,final:window.cxProgramRuns||0});
  },{once:true});
})();
