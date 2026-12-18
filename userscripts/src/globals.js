// Bind the free names used by upstream to this document's captured intrinsics.
const { Object, Promise, JSON, global, location, console: logging, call: safeCall, apply: safeApply,
  bind: safeBind, nullObject: createNullObj, own: hasOwnProperty, iterate: safeIterate,
  Error: SafeError, NativeSymbol: SafeSymbol, jsonStringify, vm: builtins } = S;
const { forEach, indexOf, slice, URLToString, formDataEntries, urlSearchParamsToString } = builtins;
const { getPrototypeOf, setPrototypeOf, assign, values: objectValues } = Object;
const objectKeys = builtins.keys, arrayIsArray = S.Array.isArray, jsonParse = JSON.parse;
const __ = { __proto__: null, DEBUG: false, VM_VER: host.version };
const VIOLENTMONKEY = 'chromix', INJECT_INTO = 'injectInto', ERROR = 'error';
const IS_FIREFOX = false, PAGE_MODE_HANDSHAKE = false, cloneInto = undefined;
const kResponseType = 'responseType', kResponse = 'response', kResponseText = 'responseText',
  kResponseHeaders = 'responseHeaders', kFileName = 'fileName', kXhrType = 'xhrType';
const promiseResolve = Promise.resolve;
const SafePromiseWithResolvers = () => {
  let resolve, reject;
  const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
  return { __proto__: null, promise, resolve, reject };
};
const isFunction = value => typeof value === 'function';
const isObject = value => value != null && typeof value === 'object';
const isString = value => typeof value === 'string';
const nullObjFrom = value => assign(createNullObj(), value);
const getOwnProp = (obj, key) => {
  try { if (obj && hasOwnProperty(obj, key)) return obj[key]; } catch (_) {}
};
const setOwnProp = (obj, key, value, mutable = true, kind) =>
  kind && key === kResponseText && hasOwnProperty(obj, key) ? obj : kind
  ? Object.defineProperty(obj, key, { __proto__: null, [kind]: value, enumerable: true, configurable: mutable })
  : S.put(obj, key, value, mutable);
const safePush = (array, value) => S.put(array, array.length, value);
const safePickInto = (dst, src, keys) => {
  setPrototypeOf(dst, null);
  for (const key of S.iterate(keys)) if (src && hasOwnProperty(src, key)) dst[key] = src[key];
  return dst;
};
let counter = 0;
const safeGetUniqId = (prefix = 'VM') => prefix + '-' + host.id + '-' + ++counter;
const log = (_, context, error) => host.backend.callbackError(error);
const throwIfProtoPresent = obj => { if (getPrototypeOf(obj)) throw new SafeError('Invalid prototype'); };
