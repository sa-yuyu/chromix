// Use the decoded snapshot as VM's cache. Only optimistic writes need rollback data.
(S) => {
  'use strict';
  const { Object, JSON, Map, Error, Promise } = S;
  return function createStorage(id, initial, backend, handlers, edits) {
    const values = Object.setPrototypeOf(JSON.parse(initial), null);
    const dirty = new Map();
    let encode;
    const normalize = raw => raw?.[0] === '{' ? encode(JSON.parse(raw).value) : raw;
    function init(codec) {
      encode = codec;
      // The store emits compact JSON. Only old backup wrappers begin with '{'.
      if (S.string.includes(initial, ':"{')) {
        for (const key of S.iterate(Object.keys(values))) {
          const raw = normalize(values[key]);
          if (raw) values[key] = raw;
          else delete values[key];
        }
      }
      initial = null;
      // Replay before VM exposes the API. Delete then reinsert must move a key
      // to the end of the enumeration, so keep committed batches in order.
      if (edits) {
        for (const patch of S.iterate(JSON.parse(edits))) {
          for (const key of S.iterate(Object.keys(patch))) {
            const raw = normalize(patch[key]);
            if (raw) values[key] = raw;
            else delete values[key];
          }
        }
        edits = null;
      }
    }
    // VM mutates each key before notifying listeners and posting the batch. Capture
    // its original value here without evaluating getters or iterating user input twice.
    function remember(key) {
      if (!dirty.has(key)) dirty.set(key, { __proto__: null, pending: 0, confirmed: 0, raw: values[key] ?? null });
    }
    const writable = new S.NativeProxy(values, {
      __proto__: null,
      set(target, key, raw) {
        if (target[key] !== raw) remember(key);
        target[key] = raw;
        return true;
      },
      deleteProperty(target, key) {
        if (target[key] !== null) remember(key);
        return delete target[key];
      },
    });
    function publish(key, raw) {
      handlers.UpdatedValues({ __proto__: null, [id]: { __proto__: null, [key]: raw } });
    }
    function applyPartialUpdate(update, skip) {
      // A listener on the first key may start a write to the next key.
      for (const key of S.iterate(Object.keys(update))) {
        if (skip(key)) continue;
        dirty.delete(key);
        publish(key, normalize(update[key]));
      }
    }
    // Keep UpdatedValues separate from the write acknowledgement. A null
    // entry is enumerable until the next exchange, unless overwritten.
    let cleared;
    let sequence = 0;
    // A listener for an earlier key can write a later key in the same patch.
    const syncPartial = next => applyPartialUpdate(next, key => dirty.get(key)?.pending);
    const flush = () => {
      const patch = cleared;
      cleared = null;
      if (patch) applyPartialUpdate(patch, key => dirty.get(key)?.pending || values[key] !== null);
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
          publish(name, state.pending ? state.latest : state.raw);
          if (!state.pending) dirty.delete(name);
        }
        throw error;
      }
      for (const name of S.iterate(names)) {
        const state = dirty.get(name);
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
    return { __proto__: null, init, post, values, writable, sync, syncPartial, flush };
  };
}
