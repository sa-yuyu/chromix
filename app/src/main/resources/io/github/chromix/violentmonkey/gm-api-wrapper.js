// Port of Violentmonkey d53bb4a web/gm-api-wrapper.js: grant loop/context binding (MIT).
// GM_info, unsafeWindow policy and actual compilation are supplied by the Android host.
(S) => {
  'use strict';
  const { Object } = S;
  return function makeGmApiWrapper(grants, tables, host) {
    const { GM_API, GM_API_CTX, GM_API_CTX_GM4ASYNC, GM4_ALIAS } = tables;
    // Scripts can extend their own GM methods while GM.info stays bound to the frozen metadata.
    const gm4 = Object.create(null);
    Object.defineProperty(gm4, 'info', { __proto__: null, value: host.info, enumerable: true });
    const gm = { __proto__: null, GM: gm4, GM_info: host.info, unsafeWindow: host.unsafeWindow };
    let contextAsync;
    const context = { __proto__: null, id: host.id, async: false, resources: tables.resources, resCache: tables.resCache };
    // Reserve names so a page's fake GM implementation cannot receive script data.
    for (const group of S.iterate(S.array([GM_API, GM_API_CTX, GM_API_CTX_GM4ASYNC]))) {
      for (const name of S.iterate(Object.keys(group))) gm[name] = undefined;
    }
    if (!S.includes(grants, 'none')) for (let name of S.iterate(grants)) {
      let fn, fnAsync, gm4name;
      if (S.slice(name, 0, 3) === 'GM.' && (gm4name = S.slice(name, 3))) {
        name = 'GM_' + gm4name;
        fn = fnAsync = GM4_ALIAS[gm4name];
      }
      if (fn || (fn = GM_API_CTX[name]) || (fn = fnAsync = GM_API_CTX_GM4ASYNC[name])) {
        const ctx = fnAsync && gm4name ? contextAsync ||= Object.assign(Object.create(null), context, { __proto__: null, async: true }) : context;
        if (name === 'GM_cookie') {
          const invoke = fn;
          // S.bind binds only the receiver; expand upstream's partially-bound arguments.
          fn = Object.freeze({ __proto__: null,
            delete: (opts, cb) => S.call(invoke, ctx, 'CookieDelete', false, opts, cb),
            list: (opts, cb) => S.call(invoke, ctx, 'CookieList', true, opts, cb),
            set: (opts, cb) => S.call(invoke, ctx, 'CookieSet', false, opts, cb),
          });
        } else if (ctx.async) {
          // Snapshot and enqueue now. Preserve the original task, including abort().
          const invoke = fn;
          fn = (...args) => {
            try { return S.apply(invoke, ctx, args); }
            catch (error) { return new S.Promise((_, reject) => reject(error)); }
          };
        } else fn = S.bind(fn, ctx);
      } else if (!(fn = GM_API[name]) && (fn = name === 'window.close' && host.close
          || name === 'window.focus' && host.focus)) name = S.slice(name, 7);
      if (fn) {
        if (gm4name) gm4[gm4name] = fn;
        else gm[name] = fn;
      } else if (!gm4name && name !== 'GM_info' && S.startsWith(name, 'GM_')) gm[name] = undefined;
      // Unrecognized grants do not stop the rest of the userscript.
    }
    return gm;
  };
}
