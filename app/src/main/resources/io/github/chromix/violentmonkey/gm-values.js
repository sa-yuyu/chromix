// Port of Violentmonkey d53bb4a src/injected/web/gm-values.js (MIT).
// Host supplies the existing value codec and persistent-write transaction adapter.
// Callback registration from web/gm-api.js is kept beside its changeHooks storage.
(S) => {
  'use strict';
  const { Object, String } = S;
  return function createValues(initial, decodeValue, reportError, equivalent) {
    const values = Object.assign(Object.create(null), initial);
    const changeHooks = Object.create(null);
    let listenerSequence = 0;

    function notifyChange(hooks, key, val, raw, oldRaw, remote = false) {
      const oldVal = oldRaw === undefined ? undefined : decodeValue(oldRaw);
      const newVal = val === undefined && raw !== undefined ? decodeValue(raw) : val;
      // Upstream snapshots callbacks before invoking them. Registration/removal in
      // a callback takes effect on the next change, not halfway through this one.
      for (const fn of S.iterate(Object.values(hooks))) {
        try { S.Promise.resolve(S.call(fn, undefined, key, oldVal, newVal, remote)).catch(reportError); }
        catch (error) { reportError(error); }
      }
    }
    function applyPartialUpdate(update, remote = true, originals, skip) {
      for (const key of S.iterate(Object.keys(update))) {
        if (skip?.(key)) continue;
        const raw = update[key] === null ? undefined : update[key];
        const oldRaw = values[key];
        if (raw !== undefined) values[key] = raw;
        else delete values[key];
        const hooks = changeHooks[key];
        if (hooks && oldRaw !== raw && !equivalent(oldRaw, raw)) notifyChange(hooks, key,
          !remote && originals ? originals[key] : undefined, raw, oldRaw, remote);
      }
    }
    function addValueChangeListener(key, fn) {
      if (typeof key !== 'string') key = String(key);
      if (typeof fn !== 'function') return;
      const hooks = changeHooks[key] ||= Object.create(null);
      const index = S.indexOf(Object.values(hooks), fn);
      let listenerId = index >= 0 && Object.keys(hooks)[index];
      if (!listenerId) { listenerId = 'VMvc' + ++listenerSequence; hooks[listenerId] = fn; }
      return listenerId;
    }
    function removeValueChangeListener(listenerId) {
      for (const key of S.iterate(Object.keys(changeHooks))) {
        const hooks = changeHooks[key];
        if (S.own(hooks, listenerId)) {
          delete hooks[listenerId];
          if (!Object.keys(hooks).length) delete changeHooks[key];
          break;
        }
      }
    }
    return { __proto__: null, values, applyPartialUpdate, addValueChangeListener, removeValueChangeListener };
  };
}
