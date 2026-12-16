(() => {
  const here = new URL(location.href);
  const kind = here.searchParams.get('case');
  const dir = new URL('.', here);
  const doc = performance.timeOrigin + ':' + Math.random();
  const hasOpener = !!window.opener;
  const first = window.chromixMark || 0;
  const report = (phase, values) => fetch(new URL('report', dir), {
    method: 'POST', body: JSON.stringify({kind, phase, doc, ...values})
  });
  window.chromixProbe = function (phase) {
    const key = phase + '-' + Math.random().toString(36).slice(2);
    const clock = performance.now();
    const send = (part, details) => report(phase, {part, key, ms:Math.round(performance.now()-clock), ...details});
    send('visible', {visible:!document.hidden, first, runs:window.chromixMark || 0, discarded:!!document.wasDiscarded});
    for (const name of ['control','admanager']) {
      const el = document.createElement('script');
      el.src = new URL(name+'.js?probe='+key,dir);
      el.onload = el.onerror = e => send(name, {event:e.type, count:window[name+key] || 0});
      document.head.append(el);
    }
    document.dispatchEvent(new CustomEvent('chromix-probe', {detail:key}));
  };
  document.addEventListener('chromix-reply', e => {
    const reply = JSON.parse(e.detail);
    report(reply.key.split('-')[0], reply);
  });
  addEventListener('load', () => {
    report('load', {first, hasOpener, ready:document.documentElement.dataset.probeReady || '', runs:window.chromixMark || 0});
    if (kind !== 'top') return;
    window.chromixProbe('initial');
    const link = document.querySelector('a');
    if (link) {
      const started = performance.now();
      // Chrome can still consume taps during the native tab transition, even
      // after the new renderer has focus. Require a stable hit across frames.
      let since;
      const inspect = () => {
        const now = performance.now();
        const hit = !document.hidden && document.hasFocus() && document.elementFromPoint(innerWidth/2, innerHeight/2) === link;
        since = hit ? (since ?? now) : undefined;
        const stable = hit && now - since >= 400;
        if (stable || now - started > 2200) {
          report('paint', {hit:stable, focus:document.hasFocus()});
        } else requestAnimationFrame(inspect);
      };
      link.addEventListener('click', event => {
        if (event.isTrusted) report('click', {visible:!document.hidden});
      });
      requestAnimationFrame(inspect);
    }
    let cycle = 0;
    document.addEventListener('visibilitychange', () => {
      if (document.hidden) return;
      const current = ++cycle;
      for (const ms of [0,250,750,1500,4000]) {
        const probe = () => {
          if (cycle === current && !document.hidden) window.chromixProbe('v'+current+'t'+ms);
        };
        if (ms === 0) probe(); else setTimeout(probe,ms);
      }
    });
  });
})();
