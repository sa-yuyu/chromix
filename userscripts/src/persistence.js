// Persist VM patches. Keep confirmed data separate from the optimistic VM cache.
(S) => {
  'use strict';
  const { Object, JSON, Map, Error, Promise } = S;
  return function createStorage(id, initial, backend, handlers) {
    const values = Object.create(null), committed = Object.create(null);
    let encode;
    const normalize = raw => raw?.[0] === '{' ? encode(JSON.parse(raw).value) : raw;
    function remember(key, raw) {
      if (raw) committed[key] = normalize(raw);
      else delete committed[key];
    }
    function init(codec) {
      encode = codec;
      for (const key of S.iterate(Object.keys(initial || {}))) {
        remember(key, initial[key]);
        if (committed[key]) values[key] = committed[key];
      }
    }
    function applyPartialUpdate(update, skip) {
      // A listener on the first key may start a write to the next key.
      for (const key of S.iterate(Object.keys(update))) {
        if (skip(key)) continue;
        remember(key, update[key]);
        handlers.UpdatedValues({ __proto__: null, [id]: { __proto__: null, [key]: committed[key] } });
      }
    }
    // Keep UpdatedValues separate from the write acknowledgement. A null
    // entry is enumerable until the next exchange, unless overwritten.
    let cleared;
    const dirty = new Map();
    let sequence = 0;
    // A listener for an earlier key can write a later key in the same patch.
    const syncPartial = next => applyPartialUpdate(next, key => dirty.has(key));
    const flush = () => {
      const patch = cleared;
      cleared = null;
      if (patch) applyPartialUpdate(patch, key => dirty.has(key) || values[key] !== null);
    };
    const sync = next => {
      const update = Object.assign(Object.create(null), next);
      for (const key of S.iterate(Object.keys(values))) if (!S.own(next, key)) update[key] = null;
      syncPartial(update);
    };
    function post(set, update, modern) {
      const names = Object.keys(update);
      let resolve, reject;
      const promise = modern ? new Promise((yes, no) => { resolve = yes; reject = no; }) : null;
      const order = ++sequence;
      const done = reply => {
        // A reply only confirms the keys in its own write. Applying an entire failure
        // snapshot could undo a newer write to an unrelated, already clean key.
        const settled = Object.create(null);
        for (const name of S.iterate(names)) {
          const state = dirty.get(name);
          if (order > state.confirmed) {
            if (reply.valuePatch && S.own(reply.valuePatch, name)) {
              state.raw = reply.valuePatch[name];
              state.confirmed = order;
            } else if (reply.values) {
              state.raw = S.own(reply.values, name) ? reply.values[name] : null;
              state.confirmed = order;
            } else if (!reply.error) {
              state.raw = update[name];
              state.confirmed = order;
            }
          }
          if (!--state.pending) {
            dirty.delete(name);
            if (!reply.error && state.raw == null && values[name] === null) {
              delete committed[name];
              (cleared ||= Object.create(null))[name] = null;
            } else settled[name] = state.raw;
          }
        }
        syncPartial(settled);
        if (reply.error) { if (reject) reject(new Error(reply.error)); else backend.fail(reply.error); }
        else if (resolve) resolve(null);
      };
      const encoded = Object.create(null), remove = S.array([]);
      for (const key of S.iterate(names)) {
        if (set) encoded[key] = update[key] ?? '{}';
        else remove.push(key);
      }
      backend.request('values', { __proto__: null, set: encoded, remove, confirm: modern }, done);
      for (const name of S.iterate(names)) {
        let state = dirty.get(name);
        if (!state) {
          state = { __proto__: null, pending: 0, confirmed: 0, raw: committed[name] ?? null };
          dirty.set(name, state);
        }
        state.pending++;
      }
      return promise || undefined;
    }
    return { __proto__: null, init, post, values, sync, syncPartial, flush };
  };
}
