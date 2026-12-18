// Android adapter for the vendored GM API cores. No browser-extension API is assumed.
// SQLite encoding, queue confirmation and Chrome lifecycle live here.
(S, createValues, requests, bodyLimit) => {
  'use strict';
  const { Object, Array, Map, Set, JSON, Promise, String, Number, Boolean, Error, TypeError,
    URL, Uint8Array, Blob, FormData, Response, TextEncoder, DOMParser, console, location, atob, btoa } = S;
  const own = S.own;
  // Stream rejection reasons can be arbitrary values. A missing error means success on the wire.
  const describeError = error => {
    try {
      const message = S.slice(String(error && error.message || error), 0, 240);
      if (message) return message;
    } catch (_) {}
    return 'Request failed';
  };
  const encode = value => typeof value === 'number' && !Number.isFinite(value)
    ? 'n' + String(value) : JSON.stringify({ __proto__: null, value });
  const decode = value => value === 'nNaN' || value === 'nInfinity' || value === 'n-Infinity'
    ? Number(S.slice(value, 1)) : JSON.parse(value).value;
  // Android re-encodes JSON strings and exponents. Compare wrappers so a missing key,
  // an encoded undefined, null and the non-finite numeric tags stay distinct.
  const equivalent = (a, b) => a?.[0] === '{' && b?.[0] === '{'
    && JSON.stringify(JSON.parse(a)) === JSON.stringify(JSON.parse(b));

  function storage(initial, backend) {
    const core = createValues(initial || { __proto__: null }, decode, backend.callbackError, equivalent);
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

  // VM snapshots options/callbacks when the API is called, before asynchronous work.
  const requestOptions = details => {
    if (!details || typeof details !== 'object') throw new TypeError('Request details required');
    const copy = Object.assign(Object.create(null), details);
    if (copy.upload && typeof copy.upload === 'object') copy.upload = Object.assign(Object.create(null), copy.upload);
    return copy;
  };
  const requestInitError = (backend, options, error, modern) => {
    if (!modern) return requests.onRequestInitError(options, error, backend.callbackError);
    const result = new Promise((_, reject) => reject(error));
    result.abort = () => {};
    try {
      const callback = options?.onerror;
      if (typeof callback === 'function') Promise.resolve(S.call(callback, undefined, error)).catch(backend.callbackError);
    } catch (callbackError) { backend.callbackError(callbackError); }
    return result;
  };
  const prepareRequest = details => {
    const started = S.now();
    if (details.synchronous) throw new Error('Only asynchronous requests are supported');
    if (!('url' in details)) throw new TypeError('Request URL required');
    for (const field of S.iterate(S.array(['cookie', 'cookiePartition', 'fetch']))) {
      if (details[field] != null) throw new Error('Unsupported request option: ' + field);
    }
    const redirect = details.redirect == null ? 'follow' : String(details.redirect);
    if (!S.includes(S.array(['follow', 'error', 'manual']), redirect)) {
      throw new Error('Unsupported redirect option: ' + redirect);
    }
    // Empty/default and explicit text differ for VM's responseXML getter.
    let type = details.responseType || '';
    if (!S.includes(S.array(['', 'text', 'json', 'arraybuffer', 'blob', 'document', 'stream']), type)) {
      console.warn('Unknown responseType "' + String(type) + '"; using the default text response');
      type = '';
    }
    if (type === 'stream' && !S.createStream) throw new Error('ReadableStream is not supported');
    const headers = Object.create(null);
    for (const [key, value] of S.iterate(Object.entries(details.headers || { __proto__: null }))) headers[key] = String(value);
    const url = new URL(String(details.url), location.href);
    const addDefaultHeader = (name, value) => {
      if (value != null && !Object.keys(headers).some(key => S.toLowerCase(key) === S.toLowerCase(name))) headers[name] = value;
    };
    const identity = S.browserIdentity();
    if (identity.userAgent) addDefaultHeader('User-Agent', String(identity.userAgent));
    if (url.protocol === 'https:' || S.includes(S.array(['localhost', '127.0.0.1', '[::1]']), url.hostname)) {
      const quoteHint = value => '"' + S.replace(String(value), S.regex(/[\\"]/g), char => '\\' + char) + '"';
      if (Array.isArray(identity.brands)) addDefaultHeader('Sec-CH-UA', S.map(identity.brands,
        item => quoteHint(item.brand) + ';v=' + quoteHint(item.version)).join(', '));
      if (identity.mobile != null) addDefaultHeader('Sec-CH-UA-Mobile', identity.mobile ? '?1' : '?0');
      if (identity.platform != null) addDefaultHeader('Sec-CH-UA-Platform', quoteHint(identity.platform));
    }
    let method = String(details.method || 'GET');
    const upperMethod = S.toUpperCase(method);
    if (!S.regex(/^[!#$%&'*+.^_`|~0-9A-Za-z-]+$/).test(method)
        || S.includes(S.array(['CONNECT', 'TRACE', 'TRACK']), upperMethod)) throw new Error('Invalid request method');
    if (S.includes(S.array(['DELETE', 'GET', 'HEAD', 'OPTIONS', 'POST', 'PUT']), upperMethod)) method = upperMethod;
    const anonymous = details.anonymous == null ? details.withCredentials === false : Boolean(details.anonymous);
    if (anonymous) for (const key of S.iterate(Object.keys(headers))) if (S.regex(/^cookie2?$/i).test(key)) delete headers[key];
    if (details.nocache) {
      addDefaultHeader('Cache-Control', 'no-cache');
      addDefaultHeader('Pragma', 'no-cache');
    } else if (details.revalidate) {
      addDefaultHeader('Cache-Control', 'max-age=0');
    }
    const mime = details.overrideMimeType == null ? '' : String(details.overrideMimeType);
    if (mime.length > 256 || S.regex(/[\r\n]/).test(mime)) throw new Error('Invalid overrideMimeType');
    const data = { __proto__: null, url: url.href, method, redirect,
      headers, timeout: Number(details.timeout) || 0, responseType: type || 'text', overrideMimeType: mime,
      anonymous, progress: typeof details.onprogress === 'function' || typeof details.onreadystatechange === 'function',
      upload: Boolean(details.upload && typeof details.upload === 'object') };
    if (!Number.isSafeInteger(data.timeout) || data.timeout < 0 || data.timeout > 2147483647) throw new Error('Invalid request timeout');
    if (details.user != null || details.password != null) {
      data.user = details.user == null ? '' : String(details.user);
      data.password = details.password == null ? '' : String(details.password);
      if (S.includes(data.user, ':') || S.regex(/\0/).test(data.user + data.password)
          || S.encode(new TextEncoder(), data.user + data.password).length > 4096)
        throw new Error('Invalid HTTP credentials or exceeds 4 KiB');
    }
    const deadline = data.timeout && started + data.timeout;
    const checkSize = size => {
      if (!Number.isSafeInteger(size) || size < 0 || size > bodyLimit) throw new Error('Request body exceeds 16 MiB');
    };
    const textBytes = value => {
      checkSize(value.length);
      const bytes = S.encode(new TextEncoder(), value);
      checkSize(S.byteLength(bytes));
      return bytes;
    };
    const setContentType = value => {
      if (value && !Object.keys(headers).some(key => S.toLowerCase(key) === 'content-type')) headers['Content-Type'] = value;
    };
    const encodeBytes = bytes => {
      checkSize(S.byteLength(bytes));
      if (S.toBase64) { data.body = S.toBase64(bytes); return; }
      let raw = '';
      for (let offset = 0; offset < bytes.length; offset += 8192) raw += String.fromCharCode(...S.iterate(bytes.subarray(offset, offset + 8192)));
      data.body = btoa(raw);
    };
    const encodeText = value => {
      const bytes = textBytes(value);
      // JSON control-character escaping can expand text sixfold.
      if (value.length > 2 * 1024 * 1024) encodeBytes(S.viewBytes(bytes));
      else data.data = value;
    };
    let preparation, timer, reader, settled = false;
    const cancelPreparation = () => {
      if (settled) return;
      settled = true;
      if (timer != null) S.unschedule(timer);
      if (reader) {
        S.then(S.streamCancel(reader), () => {}, () => {});
        S.streamRelease(reader);
        reader = null;
      }
    };
    const readBody = async stream => {
      reader = S.streamReader(stream);
      let bytes = new Uint8Array(0), size = 0;
      for (;;) {
        const item = await S.streamRead(reader);
        if (settled || deadline && S.now() >= deadline) return;
        if (item.done) break;
        if (!S.isBytes(item.value)) throw new TypeError('ReadableStream chunks must be Uint8Array');
        const next = size + S.byteLength(item.value);
        checkSize(next);
        // Bound allocations even for streams producing many tiny chunks.
        if (next > bytes.length) {
          const capacity = S.Math.max(4096, next, bytes.length * 2);
          const grown = new Uint8Array(capacity > bodyLimit ? bodyLimit : capacity);
          grown.set(bytes);
          bytes = grown;
        }
        bytes.set(item.value, size);
        size = next;
      }
      S.streamRelease(reader);
      reader = null;
      encodeBytes(bytes.subarray(0, size));
    };
    const body = details.data;
    if (body != null && !S.includes(S.array(['GET', 'HEAD']), data.method)) {
      if (typeof body === 'string' || typeof body !== 'object') {
        const value = String(body);
        if (details.binary) {
          checkSize(value.length);
          const bytes = new Uint8Array(value.length);
          for (let i = 0; i < value.length; i++) bytes[i] = S.charCodeAt(value, i) & 255;
          encodeBytes(bytes);
        } else { encodeText(value); setContentType('text/plain;charset=UTF-8'); }
      } else if (S.isParams(body)) {
        encodeText(S.paramsString(body));
        setContentType('application/x-www-form-urlencoded;charset=UTF-8');
      } else if (S.isBuffer(body) || S.isView(body)) {
        encodeBytes(S.isBuffer(body) ? new Uint8Array(body) : S.viewBytes(body));
      } else if (S.isBlob(body)) {
        checkSize(S.blobSize(body)); setContentType(S.blobType(body));
        preparation = () => S.then(S.blobBuffer(body), value => { if (!settled) encodeBytes(new Uint8Array(value)); });
      } else if (S.isStream(body)) {
        preparation = () => S.then(readBody(body), () => {});
      } else if (S.isForm(body)) {
        let size = 0;
        const copy = new FormData();
        for (const [name, value] of S.iterate(S.formEntries(body))) {
          // Preflight a lower bound, then count the actual multipart framing in readBody.
          size += S.byteLength(textBytes(name)) + (typeof value === 'string'
            ? S.byteLength(textBytes(value)) : S.blobSize(value) + S.byteLength(textBytes(S.fileName(value))));
          checkSize(size);
          S.formAppend(copy, name, value);
        }
        preparation = () => {
          const response = new Response(copy); setContentType(S.responseType(response));
          return S.then(readBody(S.responseBody(response)), () => {});
        };
      } else throw new TypeError('Unsupported request body');
    }
    // XHR and HTTP downloads share one timeout budget across preparation and transport.
    const submit = (send, fail) => {
      const timeout = () => {
        if (settled) return;
        cancelPreparation();
        fail({ __proto__: null, error: 'Request timed out', timeout: true });
      };
      const ready = () => {
        if (settled) return;
        if (deadline) {
          data.timeout = S.Math.ceil(deadline - S.now());
          if (data.timeout <= 0) return timeout();
        }
        settled = true;
        if (timer != null) S.unschedule(timer);
        send();
      };
      if (!preparation) return ready();
      if (deadline) timer = S.schedule(timeout, S.Math.max(0, S.Math.ceil(deadline - S.now())));
      Promise.resolve().then(() => { if (!settled) return preparation(); }).then(ready, error => {
        if (settled) return;
        cancelPreparation();
        fail({ __proto__: null, error: describeError(error) });
      });
    };
    return { __proto__: null, data, submit, cancelPreparation, type };
  };
  const xhr = (backend, details, modern) => {
    let prepared;
    try { details = requestOptions(details); prepared = prepareRequest(details); }
    catch (error) { return requestInitError(backend, details, error, modern); }
    const { data, type } = prepared;
    const callbacks = requests.createRequest(details, modern, type, {
      __proto__: null,
      callbackError: backend.callbackError,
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
    let finished = false, started = false, loadStartEmitted = false, id, eventSequence = 0;
    const streamResponse = type === 'stream';
    const binaryResponse = type === 'blob' || type === 'arraybuffer';
    let received = 0, streaming = false, decoder;
    let parts = S.array([]);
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
    let latest = { __proto__: null, readyState: 1, status: 0, statusText: '', responseHeaders: '', responseText: '', response: null, responseXML: null,
      finalUrl: data.url, loaded: 0, total: 0, lengthComputable: false, context: details.context };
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
      if (started || finished) return;
      started = true; emit('onreadystatechange', { __proto__: null, ...latest });
      if (!finished && !streamResponse) {
        loadStartEmitted = true;
        emit('onloadstart', { __proto__: null, ...latest });
      }
    };
    const finish = (reply, aborted = false) => {
      if (finished) return;
      if (reply.streamed && !reply.error) {
        try {
          if (reply.result.loaded !== received) throw new Error('Incomplete response transfer');
          if (!streamResponse) {
            if (decoder) parts.push(S.decodeText(decoder));
            reply.result = { __proto__: null, ...reply.result,
              ...(binaryResponse ? { __proto__: null, base64: parts } : { __proto__: null, responseText: parts.join('') }) };
          }
        } catch (error) { reply = { __proto__: null, error: describeError(error) }; }
      } else if (streamResponse && !reply.error && reply.result) {
        try {
          if (reply.result.base64) {
            const bytes = S.fromBase64(reply.result.base64);
            if (!streamClosed && streamController) S.streamEnqueue(streamController, S.publicBytes(bytes));
          } else if (reply.result.responseText) {
            const bytes = S.encode(new TextEncoder(), String(reply.result.responseText));
            if (!streamClosed && streamController) S.streamEnqueue(streamController, S.publicBytes(bytes));
          }
        } catch (error) { reply = { __proto__: null, error: describeError(error) }; }
      }
      finished = true;
      if (id) backend.forget(id);
      const response = { __proto__: null, ...latest, ...reply.result, readyState: 4, context: details.context };
      const error = reply.error;
      const event = aborted ? 'onabort' : reply.timeout ? 'ontimeout' : error ? 'onerror' : 'onload';
      if (streamResponse) {
        if (error) { if (!streamCancelled) errorStream(error); }
        else {
          if (!loadStartEmitted) { loadStartEmitted = true; emit('onloadstart', response, true); }
          closeStream();
        }
      }
      if (error) Object.assign(response, { __proto__: null, error, status: 0, statusText: '', responseHeaders: '', responseText: '' });
      if (uploadStarted && !uploadDone) { uploadDone = true; uploadEvent(event); uploadEvent('onloadend'); }
      emit('onreadystatechange', response, !error);
      emit(event, response, !error); emit('onloadend', response, !error);
      // Lazy response getters retain their own raw body; the abort handle need not retain another copy.
      parts = S.array([]); decoder = null; lastRaw = undefined;
    };
    const abort = () => {
      if (finished) return;
      start(); if (finished) return;
      prepared.cancelPreparation();
      if (id) try { backend.cancel(id); } catch (error) { backend.fail(error); }
      finish({ __proto__: null, error: 'Request aborted' }, true);
    };
    if (streamResponse) {
      responseStream = S.createStream({
        __proto__: null,
        start(controller) { streamController = controller; },
        cancel() { streamCancelled = true; streamClosed = true; if (!finished) abort(); },
      });
    }
    const receive = reply => {
      if (finished) return;
      start(); if (finished) return;
      if (reply.event === 'xhrData') {
        try {
          if (reply.offset < received) return; // Replayed bridge batch.
          if (reply.offset !== received) throw new Error('Response chunk out of order');
          const bytes = S.fromBase64(reply.base64);
          streaming = true; received += bytes.length;
          if (streamResponse) {
            if (!streamClosed && streamController) S.streamEnqueue(streamController, S.publicBytes(bytes));
          } else if (binaryResponse) parts.push(bytes);
          else {
            if (!decoder) {
              const match = S.regex(/charset\s*=\s*["']?([^;"'\s]+)/i).exec(latest.mime || '');
              try { decoder = S.textDecoder(match ? match[1] : 'utf-8'); } catch (_) { decoder = S.textDecoder('utf-8'); }
            }
            parts.push(S.decodeText(decoder, bytes, { __proto__: null, stream: true }));
          }
          latest = { __proto__: null, ...latest, readyState: 3, loaded: received };
          if (data.progress) {
            const response = { __proto__: null, ...latest, responseText: binaryResponse || streamResponse ? '' : parts.join('') };
            emit('onreadystatechange', response, streamResponse || !binaryResponse);
            if (!finished) emit('onprogress', response, streamResponse || !binaryResponse);
          }
        } catch (error) {
          if (id) backend.cancel(id);
          finish({ __proto__: null, error: describeError(error) });
        }
        return;
      }
      if (reply.event === 'xhrEvent') {
        if (reply.sequence <= eventSequence) return;
        eventSequence = reply.sequence;
        if (reply.phase === 'upload') {
          uploadLoaded = reply.loaded; uploadTotal = reply.total;
          if (!uploadStarted) { uploadStarted = true; uploadEvent('onloadstart'); }
          if (finished) return;
          uploadEvent('onprogress');
          if (finished) return;
          if (reply.loaded === reply.total) { uploadDone = true; uploadEvent('onload'); uploadEvent('onloadend'); }
          return;
        }
        streaming ||= !!reply.result?.bodyStream;
        latest = { __proto__: null, ...latest, ...reply.result, readyState: reply.phase === 'headers' ? 2 : 3 };
        if (streaming && reply.phase === 'progress') return; // Body chunks drive renderer-visible progress.
        const response = { __proto__: null, ...latest };
        if (streamResponse && reply.phase === 'headers') {
          emit('onreadystatechange', response, true);
          if (!finished && !loadStartEmitted) {
            loadStartEmitted = true;
            emit('onloadstart', response, true);
          }
          return;
        }
        emit('onreadystatechange', response, streamResponse || reply.phase === 'progress');
        if (!finished && reply.phase === 'progress') emit('onprogress', response, true);
        return;
      }
      finish(reply);
    };
    const send = () => {
      if (finished) return;
      try { id = backend.request('xhr', data, receive); }
      catch (error) { start(); finish({ __proto__: null, error: describeError(error) }); }
    };
    prepared.submit(send, reply => { start(); finish(reply); });
    Promise.resolve().then(start);
    callbacks.result.abort = abort;
    return callbacks.result;
  };

  return { __proto__: null, storage, xhr, requestOptions, prepareRequest, requestInitError, describeError };
}
