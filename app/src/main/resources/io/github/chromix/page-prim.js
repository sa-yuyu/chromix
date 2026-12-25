/*cp:__INHERIT_SECRET__*/(() => {
  'use strict';
  const g = globalThis;
  const k = __PAGE_PRIM_KEY__;
  if (Object.prototype.hasOwnProperty.call(g, k)) return;
  const freeze = Object.freeze;
  const apply = Reflect.apply;
  const bind = Function.prototype.bind;
  const call = apply(bind, Function.prototype.call, [Function.prototype.call]);
  const log = apply(bind, console.debug, [console]);
  const wakeName = __WAKE_BINDING__;
  const wakeFn = typeof g[wakeName] === 'function' ? g[wakeName] : null;
  try { delete g[wakeName]; } catch (_) {}
  const secret = __PAGE_STAGE_SECRET__;
  const URLCtor = URL;
  const urlDesc = (p) => Object.getOwnPropertyDescriptor(URLCtor.prototype, p)?.get;
  const locDesc = (p) => Object.getOwnPropertyDescriptor(location, p)?.get || Object.getOwnPropertyDescriptor(Location.prototype, p)?.get;
  const perfDesc = Object.getOwnPropertyDescriptor(Performance.prototype, 'timeOrigin')?.get;
  const winDesc = (p) => Object.getOwnPropertyDescriptor(g, p)?.get || Object.getOwnPropertyDescriptor(Window.prototype, p)?.get;
  const queue = [];
  const claimed = { __proto__: null };
  let flushed = false;
  let runtimeFactory = null;
  const arrPush = Array.prototype.push;
  const prim = freeze({
    __proto__: null,
    apply, call, bind, log, logging: console, parse: JSON.parse,
    hasOwn: Object.prototype.hasOwnProperty,
    URL: URLCtor,
    urlProto: urlDesc('protocol'), urlHost: urlDesc('hostname'), urlPort: urlDesc('port'),
    urlPath: urlDesc('pathname'), urlSearch: urlDesc('search'), urlHref: urlDesc('href'),
    urlUser: urlDesc('username'), urlPass: urlDesc('password'),
    strSplit: String.prototype.split, strEndsWith: String.prototype.endsWith,
    strStartsWith: String.prototype.startsWith, strIndexOf: String.prototype.indexOf,
    strLastIndexOf: String.prototype.lastIndexOf, strSlice: String.prototype.slice,
    strReplace: String.prototype.replace, strLower: String.prototype.toLowerCase,
    arrSome: Array.prototype.some, arrIncludes: Array.prototype.includes, arrPush,
    RegExp, reExec: RegExp.prototype.exec,
    readHref: locDesc('href'), readProto: locDesc('protocol'),
    readTimeOrigin: perfDesc, readOpener: winDesc('opener'),
    claim(s, id) {
      if (s !== secret || claimed[id]) return false;
      return claimed[id] = true;
    },
    setRuntime(s, fn) {
      if (s !== secret || runtimeFactory || typeof fn !== 'function') return;
      runtimeFactory = fn;
    },
    createRuntime(s, key, token, scripts, version, platform, execution) {
      if (s !== secret || !runtimeFactory) throw new Error('Runtime unavailable');
      return apply(runtimeFactory, undefined, [key, token, scripts, version, platform, execution]);
    },
    wake(s, msg) { if (s === secret && wakeFn) apply(wakeFn, g, [msg]); },
    enqueue(s, fn) {
      if (s !== secret) return;
      if (flushed) { try { fn(); } catch (_) {} } else { apply(arrPush, queue, [fn]); }
    },
    flush(s) {
      if (s !== secret || flushed) return;
      flushed = true;
      for (let i = 0; i < queue.length; i++) {
        const fn = queue[i];
        queue[i] = null;
        try { fn(); } catch (_) {}
      }
      queue.length = 0;
    },
  });
  Object.defineProperty(g, k, { __proto__: null, value: prim, enumerable: false, writable: false, configurable: false });
})();
