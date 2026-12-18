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
    function publish(key, raw) {
      handlers.UpdatedValues({ __proto__: null, [id]: { __proto__: null, [key]: raw } });
    }
    function applyPartialUpdate(update, skip) {
      // A listener on the first key may start a write to the next key.
      for (const key of S.iterate(Object.keys(update))) {
        if (skip(key)) continue;
        remember(key, update[key]);
        publish(key, committed[key]);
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
    function acknowledge(names, update, order, reply) {
      // A late failure snapshot must not undo a newer confirmation or unrelated keys.
      const settled = Object.create(null);
      for (const name of S.iterate(names)) {
        const state = dirty.get(name);
        if (order > state.confirmed) {
          const patch = reply.valuePatch && S.own(reply.valuePatch, name) ? reply.valuePatch : reply.values;
          if (patch || !reply.error) {
            state.raw = patch ? patch[name] : update[name];
            state.confirmed = order;
          }
        }
        if (--state.pending) continue;
        dirty.delete(name);
        if (!reply.error && state.raw == null && values[name] === null) {
          delete committed[name];
          (cleared ||= Object.create(null))[name] = null;
        } else settled[name] = state.raw;
      }
      syncPartial(settled);
    }
    function enqueue(set, update, modern, done) {
      const names = Object.keys(update);
      const order = ++sequence;
      const encoded = Object.create(null), remove = S.array([]);
      for (const key of S.iterate(names)) {
        if (set) encoded[key] = update[key] ?? '{}';
        else remove.push(key);
      }
      try {
        backend.request('values', { __proto__: null, set: encoded, remove, confirm: modern }, reply => {
          acknowledge(names, update, order, reply);
          done(reply.error);
        });
      } catch (error) {
        // VM already changed its cache. Restore only this failed write, preserving
        // an earlier pending value and changes made by reentrant listeners.
        for (const name of S.iterate(names)) {
          if (values[name] !== (set ? update[name] : undefined)) continue;
          const state = dirty.get(name);
          publish(name, state ? state.latest : committed[name]);
        }
        throw error;
      }
      for (const name of S.iterate(names)) {
        let state = dirty.get(name);
        if (!state) {
          state = { __proto__: null, pending: 0, confirmed: 0, raw: committed[name] ?? null };
          dirty.set(name, state);
        }
        state.latest = update[name];
        state.pending++;
      }
    }
    function post(set, update, modern) {
      if (modern) return new Promise((resolve, reject) => {
        enqueue(set, update, true, error => error ? reject(new Error(error)) : resolve(null));
      });
      enqueue(set, update, false, error => { if (error) backend.fail(error); });
    }
    return { __proto__: null, init, post, values, sync, syncPartial, flush };
  };
}
