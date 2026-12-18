// Android transport adapter for VM's tabs.js and notifications.js.
// Keep native request identities, ownership and platform limits out of the ported cores.
(S, makeTabs, makeNotifications) => {
  'use strict';
  const { Object, Map, String, Number, Boolean, Promise, Error, URL, TextEncoder, location } = S;
  const routes = new Map();
  function forScript(id, name, backend, imageAddress) {
    const tabs = new Map();
    let tabHandlers;
    const createTab = makeTabs({ __proto__: null,
      addHandlers(handlers) { tabHandlers = handlers; },
      post(command, payload) {
        if (command === 'TabOpen') {
          const { key, data } = payload, wire = id + ':' + key;
          const state = { __proto__: null, wire, closing: false };
          const finish = () => {
            if (tabs.get(key) !== state) return;
            tabs.delete(key); routes.delete(wire);
            backend.invoke(tabHandlers.TabClosed, key);
          };
          tabs.set(key, state); routes.set(wire, finish);
          try { backend.request('openTab', { __proto__: null, ...data, tab: wire }, reply => {
            if (reply.error) { backend.fail(reply.error); finish(); }
          }); } catch (error) { tabs.delete(key); routes.delete(wire); throw error; }
        } else {
          const state = tabs.get(payload);
          if (!state || state.closing) return;
          state.closing = true;
          try { backend.request('closeTab', { __proto__: null, tab: state.wire }, reply => {
            if (reply.error) { state.closing = false; backend.fail(reply.error); }
          }); } catch (error) { state.closing = false; throw error; }
        }
      },
    });
    function openInTab(options) {
      for (const [key, value] of S.iterate(Object.entries(options))) {
        if (!S.includes(S.array(['url', 'active', 'insert', 'setParent']), key) && value) throw new Error('Unsupported tab option: ' + key);
      }
      const url = new URL(String(options.url), location.href);
      if (!S.includes(S.array(['http:', 'https:']), url.protocol) || url.username || url.password) throw new Error('Only HTTP/HTTPS tabs are supported');
      return createTab({ __proto__: null, url: url.href, active: options.active === undefined || Boolean(options.active),
        insert: options.insert === undefined || Boolean(options.insert),
        setParent: options.setParent === undefined || Boolean(options.setParent) });
    }
    function prepareNotification(options, tag) {
      if (options.highlight) throw new Error('Notification highlight is not supported');
      const data = { __proto__: null, text: String(options.text), title: String(options.title || name),
        tag: String(tag ?? ''), image: imageAddress(options.image),
        silent: Boolean(options.silent), timeout: Number(options.timeout) || 0 };
      if (!data.text || data.text.length > 4096 || data.title.length > 160 || data.tag.length > 128) throw new Error('Invalid notification text, title or tag');
      if (data.timeout < 0 || data.timeout > 86400000) throw new Error('Notification timeout must be between 0 and 24 hours');
      const zombieTimeout = Number(options.zombieTimeout);
      data.zombieTimeout = zombieTimeout > 0 && Number.isFinite(zombieTimeout) ? zombieTimeout : 0;
      if (data.zombieTimeout > 86400000) throw new Error('Zombie timeout exceeds 24 hours');
      for (const field of S.iterate(S.array(['url', 'zombieUrl']))) if (options[field]) {
        const address = new URL(String(options[field]), location.href);
        if (!S.includes(S.array(['http:', 'https:']), address.protocol) || address.username || address.password) throw new Error('Only HTTP/HTTPS notification URLs are supported');
        data[field] = address.href;
      }
      return data;
    }
    function notification(text, title, image, onclick) {
      // Preserve the existing (details, ondone) extension, with one snapshot of user getters.
      let tag;
      if (text && typeof text === 'object') {
        text = Object.assign(Object.create(null), text); tag = text.tag;
        if (typeof text.ondone !== 'function' && typeof title === 'function') text.ondone = title;
      }
      let handlers, logicalId, requestId, finished = false, removing = null;
      const core = makeNotifications({ __proto__: null,
        addHandlers(value) { handlers = value; },
        post(_command, options) {
          const data = prepareNotification(options, tag);
          logicalId = options.id;
          requestId = backend.request('notification', data, reply => {
            if (finished) return;
            finished = true;
            if (reply.error) { core.discard(logicalId); backend.fail(reply.error); return; }
            let prevented = false;
            if (reply.result) {
              const event = { __proto__: null, preventDefault() { prevented = true; }, get defaultPrevented() { return prevented; } };
              if (!backend.invoke(handlers.NotificationClicked, logicalId, event)) prevented = true;
            }
            if (reply.result && reply.link && !prevented) try {
              backend.request('notificationOpen', { __proto__: null, token: reply.link }, result => { if (result.error) backend.fail(result.error); });
            } catch (error) { backend.fail(error); }
            backend.invoke(handlers.NotificationClosed, logicalId);
          });
        },
        promise() {
          if (removing) return removing;
          if (finished) return Promise.resolve();
          removing = new Promise((resolve, reject) => {
            backend.request('notificationRemove', { __proto__: null, id: requestId }, reply => {
              if (reply.error) reject(new Error(reply.error)); else resolve();
            });
          });
          // Native failure can be retried; concurrent removals share one acknowledgement.
          removing.catch(() => { removing = null; });
          return removing;
        },
      });
      return S.call(core.createNotification, { __proto__: null, id }, text, title, image, onclick);
    }
    function clipboard(text, info, callback) {
      let mime = typeof info === 'string' ? info : info && (info.mimetype || info.type) || 'text/plain';
      if (mime === 'text') mime = 'text/plain';
      if (mime === 'html') mime = 'text/html';
      if (!S.includes(S.array(['text/plain', 'text/html']), mime)) throw new Error('Only text and HTML clipboard data are supported');
      text = String(text);
      if (S.encode(new TextEncoder(), text).length > 64 * 1024) throw new Error('Clipboard data exceeds 64 KiB');
      backend.request('clipboard', { __proto__: null, text, mime }, reply => {
        if (reply.error) { backend.fail(reply.error); return; }
        if (typeof callback === 'function') backend.invoke(callback);
      });
    }
    return { __proto__: null, openInTab, notification, clipboard };
  }
  return { __proto__: null, forScript, tabClosed(id) { routes.get(id)?.(); } };
}
