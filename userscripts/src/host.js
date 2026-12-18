// One upstream module instance per script and document. Never forward an
// upstream command or script-supplied identity verbatim to the native mailbox.
(S, makeApi, createStorage, page, browser, cookies, xhr, download) => {
  'use strict';
  const { Object, Map, Error, DOMParser } = S;
  return (script, record, backend, context) => {
    const { id } = script;
    const handlers = S.nullObject();
    const storage = createStorage(id, script.values, backend, handlers);
    record.sync = storage.sync;
    record.syncPartial = storage.syncPartial;
    record.flush = storage.flush;
    const resources = page.resources(script);
    const menus = page.menus(record.menus, context.imageAddress);
    const actions = browser.forScript(id, script.info?.name, backend, context.imageAddress, handlers);
    const cookie = cookies(backend);
    const active = new Map();
    const commands = S.nullObject();
    record.commands = S.nullObject();
    const meta = S.publicData(script.info || {});
    meta.grant = S.publicData(script.grants);
    meta.resources = resources.declarations;
    const host = { __proto__: null, id, backend, storage, mode: context.realm, version: context.version,
      script: { __proto__: null, meta, id, displayName: meta.name, gmi: context.info },
      info: { __proto__: null, gmi: S.nullObject(), ua: context.platform, uad: context.uaData },
      displayNames: { __proto__: null, [id]: meta.name },
      commands: { __proto__: null, [id]: commands },
      storages: { __proto__: null, [id]: storage.values },
      reportLog: context.reportLog,
      wrap: gm => gm,
      addHandlers: map => Object.assign(handlers, map),
      prepare(options, modern, file) {
        // Snapshot native transport fields once. The host owns binary conversion
        // and streaming. Upstream owns callback selection and promise settlement.
        const begin = (file ? download : xhr)(backend, options, modern);
        if (options.upload && typeof options.upload === 'object') options.upload = Object.assign(S.nullObject(), options.upload);
        const stream = options.responseType === 'stream';
        if (stream) options.responseType = 'blob';
        options.data = undefined;
        for (const group of S.iterate([options, options.upload])) {
          if (!group || typeof group !== 'object') continue;
          for (const key of S.iterate(Object.keys(group))) {
            const fn = group[key];
            if (S.startsWith(key, 'on') && typeof fn === 'function') group[key] = value => backend.invoke(fn, value);
          }
        }
        return begin;
      },
      post(command, data) {
        switch (command) {
          case 'UpdateValue': return storage.post(host.setting, data[id], false);
          case 'RegisterMenu': {
            // Only published commands are invokable. A rejected replacement keeps its previous callback.
            const key = data.key;
            try { menus.publish(key, data.val); }
            catch (error) {
              if (record.commands[key]) commands[key] = Object.assign(S.nullObject(), record.commands[key]);
              else delete commands[key];
              throw error;
            }
            record.commands[key] = Object.assign(S.nullObject(), commands[key]);
            return;
          }
          case 'UnregisterMenu': delete record.commands[data.key]; return menus.remove(data.key);
          case 'TabOpen': return actions.tab(command, data);
          case 'TabClose': if (data != null) return actions.tab(command, data);
            return context.self('closeSelf');
          case 'TabFocus': return context.self('focusSelf');
          case 'SetClipboard': return actions.clipboard(data.data, data.type, host.clipboardDone);
          case 'Notification': return actions.notification(data, host.notice);
          case 'AbortRequest': return active.get(data)?.();
          case 'CookieDelete': case 'CookieSet': case 'CookieList': return cookie.post(command, data);
          default: throw new Error('Unknown GM post: ' + command);
        }
      },
      call(command, data, node, cb) {
        switch (command) {
          case 'UA': return context.readUserAgent();
          case 'UAD': return context.readUAData();
          case 'GetResource': return resources.read(data);
          case 'AddElement': return S.call(cb, page.appendElement(node, data.tag, data.attrs));
          case 'ParseHTML': return S.call(cb, S.parseDocument(new DOMParser(), data[0], data[1]));
          case 'HttpRequest': return request(data, host.pending);
          case 'CookieDelete': case 'CookieSet': case 'CookieList': return cookie.call(command, data, cb);
          default: throw new Error('Unknown GM call: ' + command);
        }
      },
      promise(command, data) {
        switch (command) {
          case 'UAH': return context.hints(data);
          case 'UpdateValue': return storage.post(host.setting, data[id], true);
          case 'RemoveNotification': return actions.remove(data);
          case 'CookieDelete': case 'CookieSet': case 'CookieList': return cookie.promise(command, data);
          default: throw new Error('Unknown GM promise: ' + command);
        }
      },
    };
    function request({ id, events }, begin) {
      let finished = false;
      const abort = begin((type, data, contentType, upload, text) => {
        if (!upload && type === 'loadend') {
          finished = true;
          active.delete(id);
        } else if (!events[upload ? 1 : 0][type]) return false;
        // Preserve the responseText prefix associated with this progress event.
        // The lazy response getter still follows the upstream request state.
        if (text !== undefined) S.put(data, 'responseText', text);
        try {
          handlers.HttpRequested({ __proto__: null, id, type, data, contentType, upload });
        } catch (error) { backend.callbackError(error); }
        return true;
      });
      if (!finished) active.set(id, abort);
    }
    return makeApi(S, host);
  };
}
