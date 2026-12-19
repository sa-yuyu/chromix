import { makeGmApiWrapper } from './gm-api-wrapper';
import { GM_API, GM_API_CTX, GM_API_CTX_GM4ASYNC } from './gm-api';
import { jsonDump } from './util';
import { dumpScriptValue } from '../util';

host.init = () => {
  const script = host.script;
  const save = GM_API.GM_setClipboard;
  GM_API.GM_setClipboard = (text, type, done) => {
    const previous = host.clipboardDone;
    host.clipboardDone = done;
    try { return save(text, type); } finally { host.clipboardDone = previous; }
  };
  // A native notification has its own completion and removal acknowledgement,
  // even if another notification immediately reuses the platform tag.
  const notify = GM_API_CTX.GM_notification;
  let sequence = 0;
  GM_API_CTX.GM_notification = function (text, title, image, onclick) {
    const options = text && typeof text === 'object' ? S.Object.assign(S.nullObject(), text)
      : { __proto__: null, text, title, image, onclick };
    const click = options.onclick, done = options.ondone ?? title;
    const state = { __proto__: null, tag: options.tag, silent: false, prevented: false };
    if (typeof click === 'function') options.onclick = () => {
      const event = { __proto__: null, preventDefault() { state.prevented = true; },
        get defaultPrevented() { return state.prevented; } };
      if (!host.backend.invoke(click, event)) state.prevented = true;
    };
    if (typeof done === 'function') options.ondone = () => { if (!state.silent) host.backend.invoke(done); };
    const previous = host.notice;
    host.notice = state;
    try { return S.call(notify, { __proto__: null, id: this.id + ':' + ++sequence }, options); }
    finally { host.notice = previous; }
  };
  const open = GM_API.GM_openInTab;
  GM_API.GM_openInTab = (url, opts) => {
    const tab = open(url, opts);
    let onclose = null;
    return { __proto__: null, get closed() { return tab.closed; }, close: tab.close,
      get onclose() { return onclose; },
      set onclose(fn) { onclose = fn; tab.onclose = typeof fn === 'function' ? () => host.backend.invoke(fn) : null; } };
  };
  const download = GM_API_CTX_GM4ASYNC.GM_download;
  GM_API_CTX_GM4ASYNC.GM_download = function (input, name) {
    if (S.isBlob(input)) input = { __proto__: null, url: input, name };
    return S.call(download, this, input, name);
  };
  const add = GM_API_CTX.GM_addValueChangeListener;
  const listeners = new S.WeakMap();
  GM_API_CTX.GM_addValueChangeListener = function (key, fn) {
    if (typeof fn === 'function') {
      const callback = fn;
      if (!listeners.has(fn)) listeners.set(fn, (...args) => host.backend.invoke(callback, ...S.iterate(args)));
      fn = listeners.get(fn);
    }
    return S.call(add, this, key, fn);
  };
  host.storage?.init(value => dumpScriptValue(value, jsonDump));
  const { gm } = makeGmApiWrapper(script);
  // Reserve even ungranted names against page globals. The real wrapper is
  // installed by the compiler after all of these bindings have been prepared.
  for (const group of S.iterate([GM_API, GM_API_CTX, GM_API_CTX_GM4ASYNC])) {
    for (const name of S.iterate(S.Object.keys(group))) if (!(name in gm)) gm[name] = undefined;
  }
  if (!('unsafeWindow' in gm)) gm.unsafeWindow = undefined;
  return gm;
};
