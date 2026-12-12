// Port of Violentmonkey d53bb4a src/injected/web/gm-api.js (MIT).
// Keep the upstream API/context/async tables; Android capabilities enter via host.
(S) => {
  'use strict';
  const { Object, Array, Promise, String, Error } = S;
  const resolveOrReturn = (context, value) => context.async ? Promise.resolve(value) : value;
  return function makeApi(host) {
    const storage = host.storage;
    const resources = host.resources.declarations, resCache = Object.create(null), commands = Object.create(null);
    let styleSequence = 0;
    const GM4_ALIAS = Object.create(null);
    const GM_API_CTX_GM4ASYNC = {
      __proto__: null,
      GM_cookie: gmCookieInvoker,
      GM_deleteValue(key) { return storage.change({ __proto__: null }, S.array([key]), this.async); },
      GM_deleteValues(keys) { return storage.change({ __proto__: null }, keys, this.async); },
      GM_getValue(key, def) { return resolveOrReturn(this, storage.get(key, def)); },
      GM_getValues(what) {
        const result = Object.create(null), isArray = Array.isArray(what);
        // Retain this module's existing no-argument "read all" extension.
        const names = what === undefined ? Object.keys(storage.values) : isArray ? what : Object.keys(what);
        for (const key of S.iterate(names)) {
          if (S.own(storage.values, key)) result[key] = storage.get(key);
          else if (!isArray) result[key] = what[key];
        }
        return resolveOrReturn(this, S.publicObject(result));
      },
      GM_listValues() { return resolveOrReturn(this, S.publicData(Object.keys(storage.values))); },
      GM_setValue(key, value) { return storage.change({ __proto__: null, [String(key)]: value }, S.array([]), this.async); },
      GM_setValues(values) { return storage.change(values, S.array([]), this.async); },
      GM_download(options, name) {
        try {
          // Direct Blob/File is an Android extension to VM's string/details signatures.
          options = typeof options === 'string' || S.isBlob(options)
            ? { __proto__: null, url: options, name } : Object.assign(Object.create(null), options);
          name = options.name;
          if (name != null && typeof name !== 'string') throw new Error('Parameter "name" must be a string.');
          Object.assign(options, { __proto__: null, responseType: 'blob', overrideMimeType: 'application/octet-stream' });
        } catch (error) { return host.requestInitError(options, error, this.async); }
        return host.download(options, this.async);
      },
      // Android extensions: upstream has no persistent per-tab data backend here.
      GM_getTab(callback) { return host.tabData('getTab', null, callback, this.async); },
      GM_getTabs(callback) { return host.tabData('getTabs', null, callback, this.async); },
      GM_saveTab(value, callback) { return host.tabData('saveTab', value, callback, this.async); },
    };
    const GM_API_CTX = {
      __proto__: null,
      GM_addValueChangeListener: storage.addValueChangeListener,
      GM_removeValueChangeListener: storage.removeValueChangeListener,
      GM_getResourceText(name) { return getResource(this, name); },
      GM_getResourceURL: GM4_ALIAS.getResourceUrl = function (name, blob) {
        return getResource(this, name, !!blob, blob === undefined);
      },
      GM_registerMenuCommand(text, cb, opts) {
        opts = Object.assign(Object.create(null), opts);
        opts.text = text = String(text);
        if (!text) throw new Error('Menu caption text is required!');
        const key = opts.id || text;
        // Publish first so Android quota/decoration errors do not leave an invisible command.
        host.menus.publish(key, opts);
        const cmd = commands[key] ||= Object.create(null);
        cmd.cb = cb; cmd.text = text;
        return key;
      },
      GM_unregisterMenuCommand(key) {
        const hub = commands;
        if (hub[key] || (key = findCommandIdByText(key, hub))) {
          delete hub[key]; host.menus.remove(key);
        }
      },
      GM_notification: host.notification,
      GM_xmlhttpRequest: GM4_ALIAS.xmlhttpRequest = GM4_ALIAS.xmlHttpRequest = function (options) { return host.xhr(options, this.async); },
    };
    // Kept for scripts installed before the port, and also accepted by VM's alias lookup.
    GM_API_CTX.GM_getResourceUrl = GM_API_CTX.GM_getResourceURL;
    const GM_API = { __proto__: null,
      GM_addElement(parent, tag, attributes) {
        return !parent ? null : typeof parent === 'string' ? webAddElement(null, parent, tag)
          : webAddElement(parent, tag, attributes);
      },
      GM_addStyle(css) {
        return webAddElement(null, 'style', { __proto__: null, textContent: css, id: 'VMst-' + host.id + '-' + ++styleSequence });
      },
      GM_log: host.log,
      GM_setClipboard(data, type, callback) {
        // VM posts synchronously without returning the bridge result. Keep our completion callback.
        host.clipboard(data, type, callback);
      },
      GM_openInTab(url, options) {
        options = Object.assign(Object.create(null), options && typeof options === 'object' ? options : { __proto__: null, active: !options });
        options.url = url;
        return host.openInTab(options);
      },
    };
    // VM gmCookieInvoker: copy options, bind script identity, select Promise/callback/post.
    function gmCookieInvoker(cmd, hasResult, opts, cb) {
      opts = Object.assign(Object.create(null), opts);
      opts.scriptId = this.id;
      if (this.async) return host.cookieBridge.promise(cmd, opts);
      if (cb) return host.cookieBridge.call(cmd, opts, null, hasResult ? cb : (res, err) => cb(err));
      host.cookieBridge.post(cmd, opts);
    }
    function webAddElement(parent, tag, attrs) {
      const el = host.appendElement(parent, tag, attrs);
      // VM's one-use thenable: delete before delivering the element to a Promise.
      S.put(el, 'then', cb => new Promise(resolve => {
        resolve(delete el.then && (typeof cb === 'function' ? S.call(cb, undefined, el) : el));
      }));
      return el;
    }
    function getResource(context, name, isBlob, isBlobAuto) {
      let res;
      const { id, resCache, resources } = context;
      const key = resources[name];
      if (key) {
        const isData = S.slice(key, 0, 5) === 'data:';
        const bucketKey = isBlob == null ? 0 : 1 + (isBlob = isBlobAuto ? !isData : isBlob);
        const bucket = resCache[bucketKey] ||= Object.create(null);
        res = isData && isBlob === false || (bucket[key] ||= host.resources.read({ __proto__: null, id, isBlob, key, raw: isData && key }));
      }
      return resolveOrReturn(context, res === true ? key : res);
    }
    function findCommandIdByText(text, hub) {
      for (const id of S.iterate(Object.keys(hub))) if (hub[id].text === text) return id;
    }
    return { __proto__: null, GM_API, GM_API_CTX, GM_API_CTX_GM4ASYNC, GM4_ALIAS, resources, resCache, commands };
  };
}
