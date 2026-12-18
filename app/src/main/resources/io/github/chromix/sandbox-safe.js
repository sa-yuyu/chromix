// Chromium adapter for Violentmonkey d53bb4a safe-globals.js and web/util.js (MIT).
// Native references stay in this closure. Never freeze or patch the website's objects.
(global) => {
  'use strict';
  const NativeObject = global.Object, NativeArray = global.Array, NativeMap = global.Map;
  const NativeSet = global.Set, NativePromise = global.Promise, NativeRegExp = global.RegExp;
  const NativeFunction = global.Function, NativeSymbol = global.Symbol;
  const apply = global.Reflect.apply, construct = global.Reflect.construct;
  const define = NativeObject.defineProperty, describe = NativeObject.getOwnPropertyDescriptor;
  const getPrototype = NativeObject.getPrototypeOf, setPrototype = NativeObject.setPrototypeOf;
  const freeze = NativeObject.freeze, keys = NativeObject.keys, ownKeys = global.Reflect.ownKeys;
  const create = NativeObject.create, arrayIsArray = NativeArray.isArray;
  const parse = global.JSON.parse, primitiveJson = global.JSON.stringify;
  const NativeString = global.String, NativeNumber = global.Number, NativeError = global.Error;
  const iterator = NativeSymbol.iterator, species = NativeSymbol.species;
  const call = (fn, owner, ...args) => apply(fn, owner, args);
  const nativeBind = NativeFunction.prototype.bind;
  const bind = (fn, ...args) => apply(nativeBind, fn, args);
  const own = bind(NativeFunction.prototype.call, NativeObject.prototype.hasOwnProperty);
  const nullObject = () => create(null);
  const put = (object, name, value, mutable = true) => define(object, name,
    { __proto__: null, value, writable: mutable, enumerable: true, configurable: mutable });
  const descriptor = (object, name) => {
    const value = describe(object, name);
    return value && setPrototype(value, null);
  };
  const find = (object, name) => {
    for (let p = object; p; p = getPrototype(p)) {
      const d = descriptor(p, name);
      if (d) return d;
    }
  };
  const reader = (object, name) => {
    const d = object && find(object, name);
    return !d ? () => undefined : d.get ? bind(d.get, object) : () => d.value;
  };
  const method = (object, name) => {
    const fn = object && object[name];
    return typeof fn === 'function' ? (owner, ...args) => apply(fn, owner, args) : undefined;
  };
  const string = nullObject();
  for (const name of ['slice', 'replace', 'indexOf', 'includes', 'startsWith',
    'toLowerCase', 'toUpperCase', 'charCodeAt', 'codePointAt']) put(string, name, method(NativeString.prototype, name));
  freeze(string);
  const safeIterator = next => freeze({ __proto__: null, next, [iterator]() { return this; } });
  const iterate = value => {
    if (arrayIsArray(value)) {
      // Use indexed reads only for own elements, so prototype getters cannot see mailbox data.
      let index = 0;
      return safeIterator(() => index < value.length
        ? { __proto__: null, value: own(value, index) ? value[index++] : (index++, undefined), done: false }
        : { __proto__: null, done: true });
    }
    if (typeof value === 'string') {
      let index = 0;
      return safeIterator(() => {
        if (index >= value.length) return { __proto__: null, done: true };
        const start = index, code = string.codePointAt(value, index); index += code > 0xffff ? 2 : 1;
        return { __proto__: null, value: string.slice(value, start, index), done: false };
      });
    }
    return value; // Internal Map/Set/FormData iterators already own their next/iterator methods.
  };
  const arrayProto = nullObject();
  const array = value => setPrototype(value, arrayProto);
  const arrayFrom = (input, mapper) => {
    const result = array([]); let index = 0;
    for (const value of iterate(input)) put(result, index, mapper ? mapper(value, index++) : (index++, value));
    return result;
  };
  function SafeArray(length = 0) { return array(new NativeArray(length)); }
  put(SafeArray, species, NativeArray, false);
  put(SafeArray, 'from', arrayFrom, false); put(SafeArray, 'isArray', arrayIsArray, false);
  put(arrayProto, 'constructor', SafeArray, false);
  put(arrayProto, iterator, function () { return iterate(this); }, false);
  // Capture methods, and adopt each returned array before another runtime operation uses it.
  for (const name of ['push', 'pop', 'shift', 'splice', 'slice', 'join', 'map', 'filter', 'some', 'every', 'findIndex', 'includes', 'indexOf']) {
    const fn = NativeArray.prototype[name];
    put(arrayProto, name, function (...args) {
      const value = apply(fn, this, args);
      return arrayIsArray(value) ? array(value) : value;
    }, false);
  }
  freeze(arrayProto); freeze(SafeArray);
  const mapProto = NativeMap.prototype, setProto = NativeSet.prototype;
  const mapGet = method(mapProto, 'get'), mapSet = method(mapProto, 'set');
  const mapHas = method(mapProto, 'has'), mapDelete = method(mapProto, 'delete');
  const mapSize = descriptor(mapProto, 'size').get;
  const mapEntries = method(mapProto, 'entries'), mapKeys = method(mapProto, 'keys'), mapValues = method(mapProto, 'values');
  const mapNext = method(getPrototype(mapEntries(new NativeMap())), 'next');
  const setAdd = method(setProto, 'add'), setHas = method(setProto, 'has'), setDelete = method(setProto, 'delete');
  const setSize = descriptor(setProto, 'size').get, setValues = method(setProto, 'values');
  const setNext = method(getPrototype(setValues(new NativeSet())), 'next');
  const wrapIterator = (value, next, pairs = false) => safeIterator(() => {
    const item = next(value);
    return { __proto__: null, done: item.done, value: pairs && !item.done ? array(item.value) : item.value };
  });
  function SafeMap(input) {
    const value = new NativeMap();
    const result = { __proto__: null,
      get: key => mapGet(value, key), has: key => mapHas(value, key), delete: key => mapDelete(value, key),
      set(key, item) { mapSet(value, key, item); return result; },
      get size() { return call(mapSize, value); },
      entries: () => wrapIterator(mapEntries(value), mapNext, true),
      keys: () => wrapIterator(mapKeys(value), mapNext), values: () => wrapIterator(mapValues(value), mapNext),
      [iterator]: () => wrapIterator(mapEntries(value), mapNext, true)
    };
    if (input) for (const pair of iterate(input)) mapSet(value, pair[0], pair[1]);
    return freeze(result);
  }
  function SafeSet(input) {
    const value = new NativeSet();
    const result = { __proto__: null,
      add(item) { setAdd(value, item); return result; }, has: item => setHas(value, item), delete: item => setDelete(value, item),
      get size() { return call(setSize, value); },
      values: () => wrapIterator(setValues(value), setNext), [iterator]: () => wrapIterator(setValues(value), setNext)
    };
    if (input) for (const item of iterate(input)) setAdd(value, item);
    return freeze(result);
  }
  const promiseThen = method(NativePromise.prototype, 'then');
  const promiseProto = create(NativePromise.prototype);
  function SafePromise(executor) { return setPrototype(new NativePromise(executor), promiseProto); }
  put(SafePromise, species, SafePromise, false);
  put(SafePromise, 'resolve', value => new SafePromise(resolve => resolve(value)), false);
  put(promiseProto, 'constructor', SafePromise, false);
  // DOM methods return native promises. Give those a private species/then chain too.
  const then = (promise, yes, no) => promiseThen(setPrototype(promise, promiseProto), yes, no);
  put(promiseProto, 'then', function (yes, no) { return then(this, yes, no); }, false);
  put(promiseProto, 'catch', function (no) { return then(this, undefined, no); }, false);
  put(promiseProto, 'finally', function (callback) {
    if (typeof callback !== 'function') return then(this, callback, callback);
    return then(this, value => then(SafePromise.resolve(callback()), () => value),
      error => then(SafePromise.resolve(callback()), () => { throw error; }));
  }, false);
  put(promiseProto, NativeSymbol.toStringTag, 'Promise', false);
  freeze(promiseProto); freeze(SafePromise);
  // The public DOM can be patched by a site too. Capture getters and methods, not just constructors.
  const nativeDocument = global.document, nativeLocation = global.location;
  const document = nullObject(), location = nullObject();
  for (const name of ['head', 'body', 'documentElement', 'readyState', 'hidden']) define(document, name,
    { __proto__: null, get: reader(nativeDocument, name), enumerable: true });
  define(location, 'href', { __proto__: null, get: reader(nativeLocation, 'href') });
  const createElement = method(global.Document?.prototype, 'createElement');
  const querySelector = method(global.Document?.prototype, 'querySelector');
  put(document, 'createElement', name => createElement(nativeDocument, name));
  const appendChild = method(global.Node?.prototype, 'appendChild');
  const setAttribute = method(global.Element?.prototype, 'setAttribute');
  const textSetter = global.Node && find(global.Node.prototype, 'textContent')?.set;
  const on = method(global.EventTarget?.prototype, 'addEventListener');
  const off = method(global.EventTarget?.prototype, 'removeEventListener');
  const fire = method(global.EventTarget?.prototype, 'dispatchEvent');
  const observerObserve = method(global.MutationObserver?.prototype, 'observe');
  const observerDisconnect = method(global.MutationObserver?.prototype, 'disconnect');
  const NativeBlob = global.Blob, NativeParams = global.URLSearchParams, NativeForm = global.FormData;
  const blobSize = NativeBlob && find(NativeBlob.prototype, 'size')?.get;
  const blobType = NativeBlob && find(NativeBlob.prototype, 'type')?.get;
  const fileName = global.File && find(global.File.prototype, 'name')?.get;
  const blobBuffer = method(NativeBlob?.prototype, 'arrayBuffer');
  const blobSlice = method(NativeBlob?.prototype, 'slice');
  const localFetch = global.fetch && bind(global.fetch, global);
  const NativeAbort = global.AbortController;
  const abortFetch = method(NativeAbort?.prototype, 'abort');
  const abortSignal = NativeAbort && find(NativeAbort.prototype, 'signal')?.get;
  const responseBlob = method(global.Response?.prototype, 'blob');
  const NativeDecoder = global.TextDecoder, decodeText = method(NativeDecoder?.prototype, 'decode');
  const NativeReadableStream = global.ReadableStream;
  const streamLocked = NativeReadableStream && find(NativeReadableStream.prototype, 'locked')?.get;
  const streamReader = method(NativeReadableStream?.prototype, 'getReader');
  const streamRead = method(global.ReadableStreamDefaultReader?.prototype, 'read');
  const streamCancel = method(global.ReadableStreamDefaultReader?.prototype, 'cancel');
  const streamRelease = method(global.ReadableStreamDefaultReader?.prototype, 'releaseLock');
  const streamCtrlProto = global.ReadableStreamDefaultController?.prototype;
  const streamCtrlEnqueue = method(streamCtrlProto, 'enqueue');
  const streamCtrlClose = method(streamCtrlProto, 'close');
  const streamCtrlError = method(streamCtrlProto, 'error');
  const readUserAgent = reader(global.navigator, 'userAgent');
  const userAgentData = reader(global.navigator, 'userAgentData')();
  const readBrands = reader(userAgentData, 'brands'), readMobile = reader(userAgentData, 'mobile');
  const readPlatform = reader(userAgentData, 'platform');
  const paramsString = method(NativeParams?.prototype, 'toString');
  const formEntries = method(NativeForm?.prototype, 'entries'), formAppend = method(NativeForm?.prototype, 'append');
  const formNext = NativeForm && method(getPrototype(formEntries(new NativeForm())), 'next');
  const responseBody = global.Response && find(global.Response.prototype, 'body')?.get;
  const responseHeaders = global.Response && find(global.Response.prototype, 'headers')?.get;
  const headerGet = method(global.Headers?.prototype, 'get');
  const encode = method(global.TextEncoder?.prototype, 'encode');
  const parseDocument = method(global.DOMParser?.prototype, 'parseFromString');
  const typedProto = getPrototype(global.Uint8Array.prototype);
  const typedBuffer = descriptor(typedProto, 'buffer').get, typedOffset = descriptor(typedProto, 'byteOffset').get;
  const typedLength = descriptor(typedProto, 'byteLength').get;
  const typedTag = descriptor(typedProto, NativeSymbol.toStringTag).get;
  const isView = global.ArrayBuffer.isView;
  const viewBuffer = descriptor(global.DataView.prototype, 'buffer').get;
  const viewOffset = descriptor(global.DataView.prototype, 'byteOffset').get;
  const viewLength = descriptor(global.DataView.prototype, 'byteLength').get;
  const bufferLength = descriptor(global.ArrayBuffer.prototype, 'byteLength').get;
  const brand = (getter, value) => { try { getter(value); return true; } catch (_) { return false; } };
  const copyPrototype = original => {
    const result = nullObject();
    for (const name of ownKeys(original)) define(result, name, descriptor(original, name));
    return result;
  };
  const urlProto = copyPrototype(global.URL.prototype), NativeURL = global.URL;
  function SafeURL(...args) { return setPrototype(construct(NativeURL, args), urlProto); }
  put(SafeURL, 'createObjectURL', bind(NativeURL.createObjectURL, NativeURL), false);
  // Its private prototype must not carry the public constructor (including Symbol.species).
  define(urlProto, 'constructor', { __proto__: null, value: SafeURL });
  freeze(urlProto); freeze(SafeURL);
  const regexProto = copyPrototype(NativeRegExp.prototype);
  const regex = value => setPrototype(value, regexProto);
  function SafeRegExp(...args) { return regex(construct(NativeRegExp, args)); }
  define(regexProto, 'constructor', { __proto__: null, value: SafeRegExp });
  const regexExec = method(NativeRegExp.prototype, 'exec');
  define(regexProto, 'exec', { __proto__: null, value: function (text) {
    const result = regexExec(this, text); return result && array(result);
  } });
  put(SafeRegExp, species, SafeRegExp, false); freeze(regexProto); freeze(SafeRegExp);
  const byteProto = copyPrototype(global.Uint8Array.prototype);
  const parentByteProto = copyPrototype(typedProto);
  setPrototype(byteProto, parentByteProto);
  const NativeBytes = global.Uint8Array;
  function SafeBytes(...args) { return setPrototype(construct(NativeBytes, args), byteProto); }
  define(byteProto, 'constructor', { __proto__: null, value: SafeBytes });
  put(SafeBytes, species, SafeBytes, false);
  put(SafeBytes, 'from', (input, mapper) => {
    const items = arrayFrom(input, mapper), bytes = new SafeBytes(items.length);
    for (let i = 0; i < items.length; i++) bytes[i] = items[i];
    return bytes;
  }, false);
  const nativeAtob = bind(global.atob, global);
  const nativeFromBase64 = typeof NativeBytes.fromBase64 === 'function'
    ? bind(NativeBytes.fromBase64, NativeBytes) : null;
  const fromBase64 = text => {
    if (nativeFromBase64) return setPrototype(nativeFromBase64(text), byteProto);
    const binary = nativeAtob(text), bytes = new SafeBytes(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = string.charCodeAt(binary, i);
    return bytes;
  };
  const byteValues = method(typedProto, 'values');
  const byteNext = method(getPrototype(byteValues(new NativeBytes())), 'next');
  put(byteProto, iterator, function () { return wrapIterator(byteValues(this), byteNext); }, false);
  freeze(parentByteProto); freeze(byteProto); freeze(SafeBytes);
  // VM web/util.js jsonDump: do not invoke Array/Object.prototype.toJSON on private messages.
  const jsonDump = (value, stack = array([])) => {
    if (value === null) return 'null';
    if (typeof value !== 'object') return primitiveJson(value);
    if (stack.includes(value)) throw new NativeError('Converting circular structure to JSON');
    stack.push(value); let result;
    if (arrayIsArray(value)) {
      result = '[';
      for (let i = 0; i < value.length; i++) result += (i ? ',' : '')
        + (jsonDump(own(value, i) ? value[i] : undefined, stack) ?? 'null');
      result += ']';
    } else {
      result = '{';
      for (const key of iterate(keys(value))) {
        const encoded = jsonDump(value[key], stack);
        if (encoded !== undefined) result += (result.length > 1 ? ',' : '') + primitiveJson(key) + ':' + encoded;
      }
      result += '}';
    }
    stack.pop(); return result;
  };
  // Native configuration/replies are plain JSON. Remove inherited properties without calling getters.
  const clone = value => {
    if (!value || typeof value !== 'object') return value;
    const result = arrayIsArray(value) ? array(new NativeArray(value.length)) : nullObject();
    for (const key of iterate(keys(value))) {
      const d = descriptor(value, key);
      if (d && own(d, 'value')) put(result, key, clone(d.value));
    }
    return result;
  };
  // Public copies retain familiar Object/Array prototypes, private configuration never does.
  const publicData = value => value === undefined ? undefined : parse(jsonDump(value));
  const publicPrototype = NativeObject.prototype;
  const publicObject = value => setPrototype(value, publicPrototype);
  const safeObject = nullObject();
  for (const name of ['create', 'freeze', 'getPrototypeOf', 'setPrototypeOf', 'is']) put(safeObject, name, NativeObject[name]);
  put(safeObject, 'getOwnPropertyDescriptor', descriptor);
  put(safeObject, 'keys', object => array(keys(object)));
  put(safeObject, 'values', object => arrayFrom(keys(object), key => object[key]));
  put(safeObject, 'entries', object => arrayFrom(keys(object), key => array([key, object[key]])));
  put(safeObject, 'fromEntries', entries => {
    const result = nullObject();
    for (const pair of iterate(entries)) put(result, pair[0], pair[1]);
    return result;
  });
  put(safeObject, 'assign', (target, ...sources) => {
    for (const source of iterate(sources)) if (source != null) for (const key of iterate(ownKeys(source))) {
      if (descriptor(source, key)?.enumerable) put(target, key, source[key]);
    }
    return target;
  });
  put(safeObject, 'defineProperty', (object, key, desc) => define(object, key, setPrototype(desc, null)));
  put(safeObject, 'defineProperties', (object, descriptors) => {
    for (const key of iterate(keys(descriptors))) define(object, key, setPrototype(descriptors[key], null));
    return object;
  });
  put(safeObject, 'getOwnPropertyDescriptors', object => {
    const result = nullObject();
    for (const key of iterate(ownKeys(object))) put(result, key, descriptor(object, key));
    return result;
  });
  const safeString = (...args) => apply(NativeString, undefined, args);
  put(safeString, 'fromCharCode', NativeString.fromCharCode); freeze(safeString);
  const safeNumber = (...args) => apply(NativeNumber, undefined, args);
  put(safeNumber, 'isSafeInteger', NativeNumber.isSafeInteger);
  put(safeNumber, 'isFinite', NativeNumber.isFinite); freeze(safeNumber);
  const logging = nullObject();
  for (const name of ['log', 'debug', 'info', 'warn', 'error']) if (global.console?.[name]) put(logging, name, bind(global.console[name], global.console));
  const vm = freeze({ __proto__: null, keys, slice: NativeString.prototype.slice,
    indexOf: NativeArray.prototype.indexOf, forEach: NativeArray.prototype.forEach,
    URLToString: NativeURL.prototype.toString,
    formDataEntries() { return wrapIterator(formEntries(this), formNext, true); },
    urlSearchParamsToString() { return paramsString(this); } });
  const Weak = global.WeakMap, weakHas = method(Weak.prototype, 'has'), weakGet = method(Weak.prototype, 'get');
  const weakSet = method(Weak.prototype, 'set');
  function SafeWeakMap() {
    const map = new Weak();
    return { __proto__: null, has: k => weakHas(map, k), get: k => weakGet(map, k), set: (k, v) => weakSet(map, k, v) };
  }
  const NativeArraySlice = NativeArray.prototype.slice, NativeArrayIncludes = NativeArray.prototype.includes;
  const NativeArrayIndexOf = NativeArray.prototype.indexOf;
  return freeze({ __proto__: null,
    vm, WeakMap: SafeWeakMap, global, NativeObject, NativeFunction, NativeSymbol, NativeProxy: global.Proxy, NativeEventTarget: global.EventTarget,
    Object: freeze(safeObject), Array: SafeArray, Map: SafeMap, Set: SafeSet,
    JSON: freeze({ __proto__: null, parse, stringify: jsonDump }), Promise: SafePromise,
    // Public GM_log arguments follow native JSON semantics, including user toJSON.
    // Private mailbox objects must continue using jsonDump above.
    jsonStringify: primitiveJson,
    String: safeString, Number: safeNumber, Boolean: global.Boolean, Error: NativeError, TypeError: global.TypeError,
    URL: SafeURL, Uint8Array: SafeBytes, Blob: NativeBlob, FormData: NativeForm, Response: global.Response,
    Event: global.Event, MouseEvent: global.MouseEvent, MutationObserver: global.MutationObserver,
    TextEncoder: global.TextEncoder, DOMParser: global.DOMParser, console: freeze(logging), document, location,
    textDecoder: label => new NativeDecoder(label), decodeText,
    browserIdentity: () => ({ __proto__: null, userAgent: readUserAgent(), brands: clone(readBrands()),
      mobile: readMobile(), platform: readPlatform() }),
    isStream: value => !!streamLocked && brand(value => call(streamLocked, value), value),
    isBytes: value => call(typedTag, value) === 'Uint8Array',
    streamReader, streamRead, streamCancel, streamRelease,
    createStream: NativeReadableStream ? source => new NativeReadableStream(source) : null,
    streamEnqueue: (controller, chunk) => streamCtrlEnqueue ? streamCtrlEnqueue(controller, chunk) : controller.enqueue(chunk),
    streamClose: controller => streamCtrlClose ? streamCtrlClose(controller) : controller.close(),
    streamError: (controller, error) => streamCtrlError ? streamCtrlError(controller, error) : controller.error(error),
    publicBytes: value => new NativeBytes(value),
    Math: freeze({ __proto__: null, max: global.Math.max, ceil: global.Math.ceil }),
    now: global.performance?.now ? bind(global.performance.now, global.performance) : global.Date.now,
    byteLength: bytes => call(typedLength, bytes), toBase64: method(NativeBytes.prototype, 'toBase64'),
    atob: nativeAtob, btoa: bind(global.btoa, global), fromBase64,
    call, apply, bind, own, put, descriptor, reader, nullObject, array, iterate, regex, string, clone,
    ownKeys: value => array(ownKeys(value)), then, appendChild, setAttribute, publicData, publicObject,
    slice: (value, ...args) => typeof value === 'string' ? string.slice(value, ...iterate(args))
      : array(call(NativeArraySlice, value, ...iterate(args))),
    includes: (value, item) => typeof value === 'string' ? string.includes(value, item) : call(NativeArrayIncludes, value, item),
    indexOf: (value, item, start) => typeof value === 'string' ? string.indexOf(value, item, start) : call(NativeArrayIndexOf, value, item, start),
    map: (value, fn) => arrayFrom(value, fn),
    replace: string.replace, startsWith: string.startsWith,
    toLowerCase: string.toLowerCase, toUpperCase: string.toUpperCase, charCodeAt: string.charCodeAt,
    setText: (node, value) => call(textSetter, node, value),
    on, off, fire, listen: (name, fn, options) => on(global, name, fn, options),
    schedule: bind(global.setTimeout, global),
    unschedule: bind(global.clearTimeout, global),
    observe: (observer, subtree = false) => observerObserve(observer, nativeDocument, { __proto__: null, childList: true, subtree }),
    findBody: () => querySelector(nativeDocument, 'body'),
    disconnect: observerDisconnect,
    blobSize: value => call(blobSize, value), blobType: value => call(blobType, value),
    fileName: value => call(fileName, value),
    isBlob: value => brand(value => call(blobSize, value), value), blobBuffer, blobSlice, responseBlob,
    localFetch,
    fetchController: () => {
      const controller = new NativeAbort();
      return { __proto__: null, signal: call(abortSignal, controller), abort: () => abortFetch(controller) };
    },
    paramsString, isParams: value => brand(paramsString, value),
    isBuffer: value => brand(value => call(bufferLength, value), value), isView,
    viewBytes: value => brand(item => call(typedBuffer, item), value)
      ? new SafeBytes(call(typedBuffer, value), call(typedOffset, value), call(typedLength, value))
      : new SafeBytes(call(viewBuffer, value), call(viewOffset, value), call(viewLength, value)),
    isForm: value => brand(formEntries, value), formEntries: value => wrapIterator(formEntries(value), formNext, true), formAppend,
    responseBody: value => call(responseBody, value), responseType: value => headerGet(call(responseHeaders, value), 'Content-Type'),
    encode: (encoder, value) => setPrototype(encode(encoder, value), byteProto), parseDocument
  });
}
