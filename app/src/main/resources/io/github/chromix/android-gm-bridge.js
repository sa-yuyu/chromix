// Android storage transactions and XHR response handling for the GM API cores.
(S, createValues, requests, transfer) => {
  'use strict';
  const { Object, Array, Map, Set, JSON, Promise, String, Number, Error,
    Uint8Array, Blob, TextEncoder, DOMParser } = S;
  const own = S.own;
  const encode = value => typeof value === 'number' && !Number.isFinite(value)
    ? 'n' + String(value) : JSON.stringify({ __proto__: null, value });
  const decode = value => value === 'nNaN' || value === 'nInfinity' || value === 'n-Infinity'
    ? Number(S.slice(value, 1)) : JSON.parse(value).value;
  // Android re-encodes JSON strings and exponents. Compare wrappers so a missing key,
  // an encoded undefined, null and the non-finite numeric tags stay distinct.
  const equivalent = (a, b) => a?.[0] === '{' && b?.[0] === '{'
    && JSON.stringify(JSON.parse(a)) === JSON.stringify(JSON.parse(b));

  function storage(initial, backend) {
    const core = createValues(initial || { __proto__: null }, decode, backend.invoke, equivalent);
    const { values } = core;
    const dirty = new Map();
    let sequence = 0;
    // A listener for an earlier key can write a later key in the same patch.
    const syncPartial = next => core.applyPartialUpdate(next, true, undefined, key => dirty.has(key));
    const sync = next => {
      const update = Object.create(null);
      for (const name of S.iterate(new Set(S.array([...S.iterate(Object.keys(values)), ...S.iterate(Object.keys(next))])))) {
        update[name] = own(next, name) ? next[name] : null;
      }
      syncPartial(update);
    };
    const change = (set, remove, modern) => {
      const encoded = Object.create(null), originals = Object.create(null);
      for (const [name, value] of S.iterate(Object.entries(set))) {
        const raw = encode(value); originals[name] = value;
        encoded[name] = raw;
      }
      remove = Array.from(remove, String);
      const names = S.array([...S.iterate(new Set(S.array([...S.iterate(Object.keys(encoded)), ...S.iterate(remove)])))]);
      if (!names.length) return modern ? Promise.resolve() : undefined;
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
            if (reply.valuePatch && own(reply.valuePatch, name)) {
              state.raw = reply.valuePatch[name];
              state.confirmed = order;
            } else if (reply.values) {
              state.raw = own(reply.values, name) ? reply.values[name] : null;
              state.confirmed = order;
            } else if (!reply.error) {
              state.raw = own(encoded, name) ? encoded[name] : null;
              state.confirmed = order;
            }
          }
          if (!--state.pending) {
            dirty.delete(name);
            settled[name] = state.raw;
          }
        }
        syncPartial(settled);
        if (reply.error) { if (reject) reject(new Error(reply.error)); else backend.fail(reply.error); }
        else if (resolve) resolve();
      };
      backend.request('values', { __proto__: null, set: encoded, remove, confirm: modern }, done);
      const update = Object.create(null);
      for (const name of S.iterate(names)) {
        let state = dirty.get(name);
        if (!state) {
          state = { __proto__: null, pending: 0, confirmed: 0, raw: own(values, name) ? values[name] : null };
          dirty.set(name, state);
        }
        state.pending++;
        state.latest = order;
        update[name] = own(encoded, name) ? encoded[name] : null;
      }
      // An earlier listener may have written a later key in this same batch.
      core.applyPartialUpdate(update, false, originals, key => dirty.get(key)?.latest !== order);
      return promise || undefined;
    };
    return { __proto__: null, values, sync, syncPartial, change,
      get(name, fallback) { name = String(name); return own(values, name) ? decode(values[name]) : fallback; },
      addValueChangeListener: core.addValueChangeListener,
      removeValueChangeListener: core.removeValueChangeListener,
    };
  }

  const xhr = transfer.create('xhr', transfer.prepareRequest, (backend, details, modern, prepared, flow, initial) => {
    const { data, type } = prepared;
    const callbacks = requests.createRequest(details, modern, type, {
      __proto__: null,
      invoke: backend.invoke,
      decodeBinary(raw, kind, mime) {
        if (typeof raw !== 'string') {
          if (kind === 'blob') return new Blob(raw, { __proto__: null, type: mime });
          let size = 0; for (const part of S.iterate(raw)) size += part.length;
          const joined = new Uint8Array(size); let offset = 0;
          for (const part of S.iterate(raw)) { joined.set(part, offset); offset += part.length; }
          return joined.buffer;
        }
        const bytes = S.fromBase64(raw);
        return kind === 'blob' ? new Blob(S.array([bytes]), { __proto__: null, type: mime }) : bytes.buffer;
      },
      parseHTML: (text, mime) => S.parseDocument(new DOMParser(), text, mime),
    });
    let loadStartEmitted = false;
    const streamResponse = type === 'stream';
    const binaryResponse = type === 'blob' || type === 'arraybuffer';
    let streaming = false, decoder;
    let binaryParts = S.array([]), text = '';
    let streamController = null, streamClosed = false, streamCancelled = false;
    let responseStream = null;
    const closeStream = () => {
      if (!streamClosed && streamController) {
        streamClosed = true;
        try { S.streamClose(streamController); } catch (_) { }
      }
    };
    const errorStream = reason => {
      if (!streamClosed && streamController) {
        streamClosed = true;
        try { S.streamError(streamController, new Error(reason)); } catch (_) { }
      }
    };
    let uploadStarted = false, uploadDone = false, uploadLoaded = 0, uploadTotal = 0;
    let latest = { __proto__: null, ...initial, responseText: '', finalUrl: data.url };
    // Convert Android cumulative snapshots into VM's response-changed event protocol.
    let lastRaw, lastMime, availableBefore = false;
    const dispatch = (event, response, available = false, upload = false) => {
      const result = { __proto__: null, ...response };
      const msg = { __proto__: null, type: event, upload, data: result, contentType: response.mime };
      const raw = streamResponse ? responseStream : binaryResponse ? result.base64 : result.responseText;
      delete result.base64; delete result.response; delete result.bodyStream;
      if (!upload) {
        const mime = requests.getContentType(msg);
        if (!available || raw == null) {
          callbacks.clearResponse(); availableBefore = false; lastRaw = undefined;
        } else if (!availableBefore || raw !== lastRaw || mime !== lastMime) {
          result.response = raw;
          lastRaw = raw; lastMime = mime; availableBefore = true;
        }
      }
      try { callbacks.receive(msg); } catch (error) { backend.callbackError(error); }
    };
    const emit = (name, value, available = false) => dispatch(S.slice(name, 2), value, available);
    const uploadEvent = name => dispatch(S.slice(name, 2), { __proto__: null,
      loaded: uploadLoaded, total: uploadTotal, lengthComputable: true, context: details.context }, false, true);
    const start = () => {
      emit('onreadystatechange', { __proto__: null, ...latest });
      if (!flow.finished && !streamResponse) {
        loadStartEmitted = true;
        emit('onloadstart', { __proto__: null, ...latest });
      }
    };
    const body = (result, streamed) => {
      if (streamed && !streamResponse) {
        if (decoder) text += S.decodeText(decoder);
        return { __proto__: null, ...result,
          ...(binaryResponse ? { __proto__: null, base64: binaryParts } : { __proto__: null, responseText: text }) };
      }
      if (!streamed && streamResponse && !streamClosed && streamController && result) {
        const bytes = result.base64 ? S.fromBase64(result.base64)
          : result.responseText ? S.encode(new TextEncoder(), String(result.responseText)) : null;
        if (bytes) S.streamEnqueue(streamController, S.publicBytes(bytes));
      }
      return result;
    };
    const complete = (event, response, success) => {
      if (streamResponse) {
        if (!success) { if (!streamCancelled) errorStream(response.error); }
        else {
          if (!loadStartEmitted) { loadStartEmitted = true; emit('onloadstart', response, true); }
          closeStream();
        }
      }
      if (!success) response.responseText = '';
      if (uploadStarted && !uploadDone) { uploadDone = true; uploadEvent(event); uploadEvent('onloadend'); }
      emit('onreadystatechange', response, success);
      emit(event, response, success); emit('onloadend', response, success);
      binaryParts = S.array([]); text = ''; decoder = null; lastRaw = undefined;
    };
    if (streamResponse) {
      responseStream = S.createStream({
        __proto__: null,
        start(controller) { streamController = controller; },
        cancel() { streamCancelled = true; streamClosed = true; flow.abort(); },
      });
    }
    const chunk = bytes => {
      streaming = true;
      if (streamResponse) {
        if (!streamClosed && streamController) S.streamEnqueue(streamController, S.publicBytes(bytes));
      } else if (binaryResponse) binaryParts.push(bytes);
      else {
        if (!decoder) {
          const match = S.regex(/charset\s*=\s*["']?([^;"'\s]+)/i).exec(latest.mime || '');
          try { decoder = S.textDecoder(match ? match[1] : 'utf-8'); } catch (_) { decoder = S.textDecoder('utf-8'); }
        }
        // Each event keeps its immutable prefix. Append only the newly decoded text.
        text += S.decodeText(decoder, bytes, { __proto__: null, stream: true });
      }
      latest = { __proto__: null, ...latest, readyState: 3, loaded: flow.received };
      if (data.progress) {
        const response = { __proto__: null, ...latest, responseText: text };
        emit('onreadystatechange', response, streamResponse || !binaryResponse);
        if (!flow.finished) emit('onprogress', response, streamResponse || !binaryResponse);
      }
    };
    const event = reply => {
      if (reply.event !== 'xhrEvent') return;
      if (reply.phase === 'upload') {
        uploadLoaded = reply.loaded; uploadTotal = reply.total;
        if (!uploadStarted) { uploadStarted = true; uploadEvent('onloadstart'); }
        if (flow.finished) return;
        uploadEvent('onprogress');
        if (flow.finished) return;
        if (reply.loaded === reply.total) { uploadDone = true; uploadEvent('onload'); uploadEvent('onloadend'); }
        return;
      }
      streaming ||= !!reply.result?.bodyStream;
      latest = { __proto__: null, ...latest, ...reply.result, readyState: reply.phase === 'headers' ? 2 : 3 };
      if (streaming && reply.phase === 'progress') return; // Body chunks drive renderer-visible progress.
      const response = { __proto__: null, ...latest };
      if (streamResponse && reply.phase === 'headers') {
        emit('onreadystatechange', response, true);
        if (!flow.finished && !loadStartEmitted) {
          loadStartEmitted = true;
          emit('onloadstart', response, true);
        }
        return;
      }
      emit('onreadystatechange', response, streamResponse || reply.phase === 'progress');
      if (!flow.finished && reply.phase === 'progress') emit('onprogress', response, true);
      return;
    };
    return { __proto__: null, result: callbacks.result, start, body, chunk, event, complete, latest: () => latest };
  });
  return { __proto__: null, storage, xhr };
}
