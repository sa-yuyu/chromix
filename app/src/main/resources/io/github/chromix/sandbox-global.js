// Adapted from Violentmonkey d53bb4a src/injected/web/gm-global-wrapper.js (MIT).
// Chromium host adapter: safe helpers, per-script descriptors and native urlchange delivery.
(S, realm) => {
  'use strict';
  const global = S.global, window = global, top = global.top;
  const Object = S.NativeObject, SafeEventTarget = S.NativeEventTarget;
  const objectPrototype = Object.prototype;
  const SafeSymbol = S.NativeSymbol, SafeProxy = S.NativeProxy, PROTO = 'prototype';
  const PAGE_MODE_HANDSHAKE = realm === 'page', IS_FIREFOX = false;
  const __ = { __proto__: null, MV3: true, DEV: false, INIT_FUNC_NAME: '' };
  const safeCall = S.call, safeBind = S.bind, createNullObj = S.nullObject;
  const describeProperty = S.descriptor, defineProperty = S.Object.defineProperty;
  const setPrototypeOf = S.Object.setPrototypeOf, getPrototypeOf = S.Object.getPrototypeOf;
  const reflectOwnKeys = S.ownKeys, toStringTagSym = SafeSymbol.toStringTag;
  const isString = value => typeof value === 'string', isFunction = value => typeof value === 'function';
  const isObject = value => value !== null && typeof value === 'object';
  const getOwnProp = (object, key, fallback) => object && S.own(object, key) ? object[key] : fallback;
  const nullObjFrom = source => S.Object.assign(createNullObj(), source);
  const safeCopy = source => setPrototypeOf(nullObjFrom(source), objectPrototype);
  const setOwnProp = (object, key, value, mutable = true, kind) => defineProperty(object, key, kind
    ? { __proto__: null, [kind]: value, enumerable: mutable, configurable: mutable }
    : { __proto__: null, value, writable: mutable, enumerable: mutable, configurable: mutable });
  const safePush = (array, value) => S.put(array, array.length, value);
  const forEach = (array, fn) => { for (let i = 0; i < array.length; i++) fn(array[i], i); };
  const filter = (array, fn) => S.array(array).filter(fn);
  const slice = S.string.slice;
  const on = function (name, handler) { S.on(this, name, handler); };
  const off = function (name, handler) { if (handler) S.off(this, name, handler); };
  const getWindowLength = S.reader(window, 'length'), getWindowParent = S.reader(window, 'parent');
  let builtinGlobals = [S.ownKeys(window).filter(key => typeof key === 'string')];
  const builtinFuncs = createNullObj();
  for (const name of ['setTimeout', 'setInterval', 'clearTimeout', 'clearInterval']) {
    const desc = describeProperty(window, name); if (desc) builtinFuncs[name] = desc;
  }
  // VM FastLookup interface, backed by a private captured Map in this host.
  const FastLookup = (map = new S.Map()) => ({ __proto__: null,
    get: key => map.get(key), set: (key, value) => map.set(key, value), delete: key => map.delete(key),
    clone: () => FastLookup(new S.Map(map)), toArray: () => S.Array.from(map.keys())
  });
  const safeConcat = (...arrays) => {
    const result = S.array([]);
    for (let i = 0; i < arrays.length; i++) for (let j = 0; j < arrays[i].length; j++) safePush(result, arrays[i][j]);
    return result;
  };


const kConsole = 'console';
const scopeSym = SafeSymbol.unscopables;
const globalDesc = createNullObj();
/** Original ~50 global functions such as setTimeout that some sites override.
 * Not saving all globals because it would waste a lot of time on each page and frame. */
const globalFunctionDesc = createNullObj();
const globalKeysSet = FastLookup();
const globalKeys = (function makeGlobalKeys() {
  const kWrappedJSObject = 'wrappedJSObject';
  const isContentMode = !PAGE_MODE_HANDSHAKE;
  const names = builtinGlobals[0]; // `window` keys
  const numFrames = safeCall(getWindowLength, window);
  // True if `names` is usable as is, but FF is bugged: its names have duplicates
  let ok = !IS_FIREFOX;
  let desc;
  let v;
  for (const key of S.iterate(names)) {
    if (+key >= 0 && key < numFrames
      || isContentMode && (
        key === __.INIT_FUNC_NAME || key === 'browser' || key === 'chrome'
      )
    ) {
      ok = false;
    } else {
      globalKeysSet.set(key, 1);
      /* Saving built-in global descriptors except constructors and onXXX events,
         checking length>=3 to prevent calling String.prototype index getters */
      if (key >= 'a' && key <= 'z' && (key.length < 3 || key[0] !== 'o' || key[1] !== 'n')
      && (desc = builtinFuncs[key] || describeProperty(window, key))) {
        setPrototypeOf(desc, null); // to read desc.XXX without calling Object.prototype getters
        (desc.enumerable && isFunction(desc.value)
          ? globalFunctionDesc
          : globalDesc
        )[key] = desc;
        if (key === kConsole && isObject(v = desc.value)) desc.value = nullObjFrom(v);
      }
    }
  }
  /* Chrome and FF page mode: `global` is `window`
     FF content mode: `global` is different, some props e.g. `isFinite` are defined only there */
  if (global !== window) {
    forEach(builtinGlobals[1], key => {
      if (!(+key >= 0 && key < numFrames)) {
        // Using `!` to avoid the need to use and safe-guard isNaN
        globalKeysSet.set(key, -1);
        ok = false;
      }
    });
  }
  // wrappedJSObject is not included in getOwnPropertyNames so we add it explicitly.
  if (!__.MV3
  && IS_FIREFOX
  && !PAGE_MODE_HANDSHAKE
  && kWrappedJSObject in global
  && !globalKeysSet.get(kWrappedJSObject)) {
    globalKeysSet.set(kWrappedJSObject, 1);
    if (ok) setOwnProp(names, names.length, kWrappedJSObject);
  }
  return ok ? names : globalKeysSet.toArray();
}());
const inheritedDesc = createNullObj();
const urlchangeDesc = { __proto__: null, configurable: true, enumerable: true, get() {}, set(_) {} };

const isChildWindowKey = key => isString(key) /* skipping Symbol as it throws on conversion */
  && (key = +key) >= 0 /* is number */
  && (key === (key | 0)) /* is 32-bit integer, no fraction */
  && key < safeCall(getWindowLength, window);

const updateGlobalDesc = name => {
  let src;
  let isChild;
  const descFn = globalFunctionDesc[name];
  const desc = descFn
    || inheritedDesc[name]
    || (src = globalKeysSet.get(name) || (isChild = isChildWindowKey(name)))
    && describeProperty(src = src > 0 ? window : global, name);
  if (!desc) return;
  if (!descFn) setPrototypeOf(desc, null);
  else if (__.DEV && getPrototypeOf(desc)) throw 'proto must be null';
  /* ~45 enumerable action functions belong to `window` and need to be bound to it,
   * the non-enum ~10 can be unbound, and `eval` MUST be unbound to run in scope. */
  if (descFn) {
    // TODO: switch to SafeProxy and preserve thisArg when it's not our wrapper or its cache?
    const fn = safeBind(desc.value, src === global ? global : window);
    desc.value = defineProperty(fn, 'name', { __proto__: null, value: name });
    globalFunctionDesc[name] = undefined;
    globalDesc[name] = desc;
  } else if (!isChild) {
    // Using `!` to avoid the need to use and safe-guard isNaN
    globalDesc[name] = desc;
  }
  return desc;
};
forEach([SafeEventTarget, Object], src => {
  src = src[PROTO];
  for (const key of S.iterate(reflectOwnKeys(src))) {
    const desc = describeProperty(src, key);
    setPrototypeOf(desc, null); // to read desc.XXX without calling Object.prototype getters
    (isFunction(desc.value) ? globalFunctionDesc : inheritedDesc)[key] = desc;
  }
});
builtinGlobals = null; // eslint-disable-line no-global-assign

function makeGlobalWrapper(local, grantless, withUrlChange = false) {
  let globals = globalKeysSet; // will be copied only if modified
  let urlchangeEnabled = Boolean(withUrlChange);
  /* Browsers may return [object Object] for Object.prototype.toString(window)
     on our `window` proxy so jQuery libs see it as a plain object and throw
     when trying to clone its recursive properties like `self` and `window`. */
  setOwnProp(local, toStringTagSym, () => 'Window', false, 'get');
  const events = createNullObj();
  const handlers = createNullObj();
  const wrapper = new SafeProxy(local, {
    __proto__: null,
    defineProperty(_, name, desc) {
      if (name in local
      || urlchangeEnabled && name === 'onurlchange'
      || !(_ = globalDesc[name] || updateGlobalDesc(name))
      || _.configurable) {
        if (grantless) grantless[name] = 1;
        /* It's up to caller to protect proto */// eslint-disable-next-line no-restricted-syntax
        return defineProperty(local, name, desc);
      }
    },
    deleteProperty(_, name) {
      if (urlchangeEnabled && name === 'onurlchange') {
        urlchangeEnabled = false;
        const removed = delete local[name];
        if (grantless) grantless[name] = 1;
        return removed || true;
      }
      if ((_ = delete local[name])
      && (_ = globalDesc[name] || updateGlobalDesc(name))
      && (_ = _.configurable)) {
        if (globals === globalKeysSet) {
          globals = globalKeysSet.clone();
        }
        globals.delete(name);
      }
      if (grantless) grantless[name] = 1;
      return !!_;
    },
    get: (_, name) => {
      if (name === 'undefined' || name === scopeSym) return;
      if ((_ = local[name]) !== undefined || name in local) return _;
      return proxyDescribe(local, name, wrapper, events, handlers, true, urlchangeEnabled);
    },
    getOwnPropertyDescriptor: (_, name) => describeProperty(local, name)
      || proxyDescribe(local, name, wrapper, events, handlers, false, urlchangeEnabled),
    has: (_, name) => name in globalDesc || name in local
      || urlchangeEnabled && name === 'onurlchange'
      || updateGlobalDesc(name)
      || grantless && (grantless[name] = 0),
    ownKeys: () => makeOwnKeys(local, globals, urlchangeEnabled),
    preventExtensions() {},
    set(_, name, value) {
      if (!(name in local)) proxyDescribe(local, name, wrapper, events, handlers, false, urlchangeEnabled);
      if (grantless) grantless[name] = 1;
      local[name] = value;
      return true;
    },
  });
  return wrapper;
}

function makeOwnKeys(local, globals, urlchangeEnabled) {
  /** Note that arrays can be eavesdropped via prototype setters like '0','1',...
   * on `push` and `arr[i] = 123`, as well as via getters if you read beyond
   * its length or from an unassigned `hole`. */
  const frameIndexes = [];
  const len = safeCall(getWindowLength, window);
  for (let i = 0, str; i < len && getOwnProp(window, str = `${i}`); i += 1) {
    if (!(str in local)) safePush(frameIndexes, str);
  }
  const extra = urlchangeEnabled && !globals.get('onurlchange') && !S.own(local, 'onurlchange')
    ? ['onurlchange'] : [];
  return safeConcat(
    frameIndexes,
    globals === globalKeysSet ? globalKeys : globals.toArray(),
    extra,
    filter(reflectOwnKeys(local), key => !globals.get(key)),
  );
}

function proxyDescribe(local, name, wrapper, events, handlers, returnAsValue, urlchangeEnabled) {
  let known;
  let desc = (known = globalDesc[name])
    || (urlchangeEnabled && name === 'onurlchange' ? urlchangeDesc : updateGlobalDesc(name));
  if (!desc) return;
  desc = nullObjFrom(desc);
  let { get, set, value } = desc;
  const isChild = !known && isChildWindowKey(name);
  const isWindow = value === window
    || name === 'window'
    || name === 'self'
    || name === 'globalThis'
    || name === 'top' && window === top // `top` is unforgeable
    || name === 'parent' && window === safeCall(getWindowParent, window);
  if (isWindow) {
    value = desc.value = wrapper;
    get = false;
    delete desc.get;
    delete desc.set;
  } else if (get && set && isString(name)
    // Spoofed String index getters won't be called within length, length itself is unforgeable
    && name.length >= 3 && name[0] === 'o' && name[1] === 'n'
  ) {
    setWindowEvent(desc, name, events, handlers, wrapper);
  } else {
    if (get) desc.get = safeBind(get, window);
    if (set) desc.set = safeBind(set, window);
    if (value && name === kConsole) desc.value = value = safeCopy(value);
  }
  if (!isChild) {
    defineProperty(local, name, desc); /* proto is null */// eslint-disable-line no-restricted-syntax
  }
  return !returnAsValue ? desc
    : !get ? value
      : isChild ? global[name]
        : local[name];
}

function setWindowEvent(desc, name, events, handlers, wrapper) {
  name = slice(name, 2);
  desc.get = () => events[name] || null;
  desc.set = fn => {
    safeCall(off, window, name, handlers[name]);
    if (isFunction(fn)) {
      events[name] = fn;
      // the handler will be unique so that one script couldn't remove something global
      // like console.log set by another script
      safeCall(on, window, name, handlers[name] = (
        // FF chokes on safeBind because the result belongs to Vault's window
        IS_FIREFOX && PAGE_MODE_HANDSHAKE
          ? evt => safeCall(fn, wrapper, evt)
          : safeBind(fn, wrapper)
      ));
    } else {
      delete events[name]; delete handlers[name];
    }
  };
}

  return S.Object.freeze({ __proto__: null,
    urlchange() {
      // This module synthesizes urlchange. Register its descriptor without patching the real window.
      if (!globalKeysSet.get('onurlchange')) safePush(globalKeys, 'onurlchange');
      globalKeysSet.set('onurlchange', 1);
      globalDesc.onurlchange = { __proto__: null, configurable: true, enumerable: true, get() {}, set(_) {} };
    },
    compile(source, sourceUrl, local, grantNone, topLevelAwait = false, withUrlChange = false) {
      // VM preinject-prepare.js uses an async inner arrow only when the metadata
      // opts in. @require and user source share its scope and execution order.
      const inner = (topLevelAwait ? 'async ' : '') + '(define,module,exports)=>{\n' + source + '\n}';
      if (grantNone) {
        // @grant none opts out of the global Proxy, while retaining the current injection realm.
        const names = S.Object.keys(local), args = S.Array.from(names, name => local[name]);
        const fn = new S.NativeFunction(...S.iterate(names), 'return (' + inner + ')();\n//# sourceURL=' + sourceUrl);
        return () => S.apply(fn, global, args);
      }
      const wrapper = makeGlobalWrapper(local, undefined, withUrlChange);
      // VM's inner with(c) caches resolved globals and avoids repeated proxy lookups.
      S.put(local, 'c', local);
      // As in VM preinject-prepare, with(this) supplies globals; the inner arrow hides CommonJS names.
      // No runtime/helper variable is captured by the Function constructor.
      const fn = new S.NativeFunction('with(this)with(c)return (delete c, (' + inner + ')());\n//# sourceURL=' + sourceUrl);
      return () => S.call(fn, wrapper);
    }
  });
}
