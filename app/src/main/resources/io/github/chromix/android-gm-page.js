// Android DOM/resource/panel adapter for VM's gm-api.js core.
// Presentation limits and decoded native dependency data do not belong in the API tables.
(S) => {
  'use strict';
  const { Object, Map, String, Error, URL, Uint8Array, Blob, MutationObserver, document, atob } = S;
  let menuIconLength = 0;
  function appendElement(parent, tag, attributes) {
    if (!parent) parent = (S.includes(S.array(['script', 'style', 'link', 'meta']), S.toLowerCase(String(tag))) && document.head)
      || document.body || document.documentElement;
    const element = document.createElement(tag);
    for (const [name, value] of S.iterate(Object.entries(attributes || { __proto__: null }))) {
      if (name === 'textContent') S.setText(element, value); else S.setAttribute(element, name, String(value));
    }
    if (parent) S.appendChild(parent, element);
    else if (typeof MutationObserver === 'function' && document.readyState === 'loading') {
      // Android document-start may precede the root node; stop cleanly once loading ends.
      let observer;
      const findRoot = () => (S.includes(S.array(['script', 'style', 'link', 'meta']), S.toLowerCase(String(tag))) && document.head)
        || document.body || document.documentElement;
      const onLoadEnd = () => {
        cleanup();
        const root = findRoot();
        if (root) S.appendChild(root, element);
      };
      const cleanup = () => {
        const current = observer;
        observer = null;
        if (current) S.disconnect(current);
        S.off(S.global, 'DOMContentLoaded', onLoadEnd, true);
      };
      observer = new MutationObserver(() => {
        const root = findRoot();
        if (root) { cleanup(); S.appendChild(root, element); }
      });
      S.observe(observer);
      S.listen('DOMContentLoaded', onLoadEnd, { __proto__: null, once: true, capture: true });
      const root = findRoot();
      if (root) { cleanup(); S.appendChild(root, element); }
      else if (document.readyState !== 'loading') cleanup();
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
      read({ key, isBlob }) {
        const item = byKey.get(key);
        if (!item) return true; // VM's uncached declaration sentinel: return the declared URL.
        if (isBlob == null) return item.text;
        if (isBlob === false) return item.url;
        // Java already decoded/validated dependencies; don't reinterpret original data URLs here.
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
