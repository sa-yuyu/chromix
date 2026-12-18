// Android DOM/resource/panel adapter for VM's gm-api.js core.
// Presentation limits and decoded native dependency data do not belong in the API tables.
(S) => {
  'use strict';
  const { Object, Map, String, Error, URL, Uint8Array, Blob, MutationObserver, document } = S;
  let menuIconLength = 0;
  function appendElement(parent, tag, attributes) {
    const findRoot = () => (S.includes(S.array(['script', 'style', 'link', 'meta']), S.toLowerCase(String(tag))) && document.head)
      || document.body || document.documentElement;
    if (!parent) parent = findRoot();
    const element = document.createElement(tag);
    for (const [name, value] of S.iterate(Object.entries(attributes || { __proto__: null }))) {
      if (name === 'textContent') S.setText(element, value); else S.setAttribute(element, name, String(value));
    }
    if (parent) S.appendChild(parent, element);
    else if (typeof MutationObserver === 'function' && document.readyState === 'loading') {
      // A navigation can end this document before DOMContentLoaded or the first mutation.
      const cleanup = () => {
        if (!observer) return;
        S.disconnect(observer);
        observer = null;
        S.off(S.global, 'DOMContentLoaded', onLoadEnd, true);
        S.off(S.global, 'pagehide', cleanup, true);
      };
      const tryAppend = () => {
        if (!observer) return;
        const root = findRoot();
        if (root) { cleanup(); S.appendChild(root, element); }
      };
      const onLoadEnd = () => { tryAppend(); cleanup(); };
      let observer = new MutationObserver(tryAppend);
      S.observe(observer);
      S.listen('DOMContentLoaded', onLoadEnd, { __proto__: null, once: true, capture: true });
      S.listen('pagehide', cleanup, { __proto__: null, once: true, capture: true });
      tryAppend();
      if (document.readyState !== 'loading') cleanup();
    } else if (typeof MutationObserver !== 'function') throw new Error('Document root is not available');
    return element;
  }
  function resources(script) {
    const declarations = Object.create(null), byKey = new Map();
    for (const declaration of S.iterate(script.info?.resources || S.array([]))) declarations[declaration.name] = declaration.url;
    for (const [name, item] of S.iterate(Object.entries(script.resources || { __proto__: null }))) {
      // Older runtime fixtures may omit metadata. This key is private and never fetched.
      const key = declarations[name] || (item.inline ? item.url : 'resource:' + name);
      declarations[name] = key; byKey.set(key, item);
    }
    return { __proto__: null, declarations,
      read({ key, isBlob, raw }) {
        const item = byKey.get(key);
        if (!item) return true; // VM's uncached declaration sentinel: return the declared URL.
        // VM reads inline data from the original declaration. Android may
        // already have percent-decoded the URL when caching dependencies.
        if (raw) {
          const comma = S.indexOf(raw, ',');
          const binary = S.atob(S.slice(raw, comma + 1));
          const bytes = new Uint8Array(binary.length);
          for (let i = 0; i < binary.length; i++) bytes[i] = S.charCodeAt(binary, i);
          if (isBlob == null) return S.decodeText(S.textDecoder('utf-8'), bytes);
          // The extension passes the entire data URI header as the Blob type.
          return URL.createObjectURL(new Blob(S.array([bytes]), { __proto__: null, type: S.slice(raw, 0, comma) }));
        }
        if (isBlob == null) return item.text;
        if (isBlob === false) return item.url;
        const separator = S.indexOf(item.url, ',');
        const mime = item.mime || S.replace(S.slice(item.url, 5, separator), S.regex(/;base64$/i), '');
        const bytes = S.fromBase64(S.slice(item.url, separator + 1));
        return URL.createObjectURL(new Blob(S.array([bytes]), { __proto__: null, type: mime }));
      },
    };
  }
  function menus(rows, imageAddress) {
    return { __proto__: null,
      publish(key, options) {
        const id = String(key);
        if (!rows.has(id) && rows.size >= 50) throw new Error('At most 50 menu commands per script');
        let icon = imageAddress(options.icon);
        const hint = options.title != null ? S.slice(String(options.title), 0, 512) : '';
        const previous = rows.get(id);
        if (menuIconLength - (previous?.icon.length || 0) + icon.length > 512 * 1024) icon = '';
        menuIconLength += icon.length - (previous?.icon.length || 0);
        rows.set(id, { __proto__: null, title: S.slice(options.text, 0, 160), hint, icon,
          autoClose: options.autoClose !== false });
      },
      remove(key) {
        const id = String(key), previous = rows.get(id);
        if (previous) { menuIconLength -= previous.icon.length; rows.delete(id); }
      },
    };
  }
  return { __proto__: null, appendElement, resources, menus };
}
