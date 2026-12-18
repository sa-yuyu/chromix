// Shared Android transport for GM requests and downloads. Only the adapters
// interpret XHR response types and the native file publication protocol.
(S, bodyLimit, requests) => {
  'use strict';
  const { Object, Array, Promise, String, Number, Boolean, Error, TypeError, URL, Uint8Array,
    FormData, Response, TextEncoder, console, location, btoa } = S;
  // Rejection reasons can be arbitrary values, including objects that cannot be stringified.
  const describeError = error => {
    try {
      const message = S.slice(String(error && error.message || error), 0, 240);
      if (message) return message;
    } catch (_) {}
    return 'Request failed';
  };
  const prepareRequest = (details, url = new URL(String(details.url), location.href)) => {
    const started = S.now();
    if (details.synchronous) throw new Error('Only asynchronous requests are supported');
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
      headers, timeout: details.timeout, responseType: type || 'text', overrideMimeType: mime,
      anonymous, progress: typeof details.onprogress === 'function' || typeof details.onreadystatechange === 'function',
      upload: Boolean(details.upload && typeof details.upload === 'object') };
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
        fail('Request timed out', 'timeout');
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
        fail(error);
      });
    };
    return { __proto__: null, data, submit, cancelPreparation, type };
  };

  // Snapshot user getters exactly once, including callbacks used after an async upload.
  function create(op, prepare, bind) {
    return (backend, input, modern, name) => {
      let details = input, prepared;
      try {
        if (op === 'download' && (typeof input === 'string' || S.isBlob(input))) {
          details = { __proto__: null, url: input, name };
        } else {
          if (!input || typeof input !== 'object') throw new TypeError('Request details required');
          details = Object.assign(Object.create(null), input);
        }
        if (!('url' in details)) throw new TypeError('Request URL required');
        if (details.upload && typeof details.upload === 'object') {
          details.upload = Object.assign(Object.create(null), details.upload);
        }
        const timeout = Number(details.timeout) || 0;
        if (!Number.isSafeInteger(timeout) || timeout < 0 || timeout > 2147483647) throw new Error('Invalid request timeout');
        details.timeout = timeout;
        prepared = prepare(details);
      } catch (error) {
        // VM throws synchronously only for a legacy call without an error callback.
        let callback;
        try { callback = details?.onerror; } catch (failure) { backend.callbackError(failure); }
        if (!modern && typeof callback !== 'function') throw error;
        const { cb, result } = requests.createCallbacks({ __proto__: null, onerror: callback }, modern, backend.invoke);
        cb[0].error(error);
        if (!modern) return;
        result.abort = () => {};
        return result;
      }
      return run(backend, op, details, modern, prepared, bind);
    };
  }

  function run(backend, op, details, modern, prepared, bind) {
    const { data } = prepared;
    let id, terminal, started = false, sequence = 0, received = 0;
    const initial = { __proto__: null, readyState: 1, status: 0, statusText: '', responseHeaders: '',
      response: null, responseXML: null, loaded: 0, total: 0, lengthComputable: false, context: details.context };
    const flow = { __proto__: null, send, fail, abort, cancelRequest, get id() { return id; },
      get finished() { return !!terminal; }, get received() { return received; } };
    const adapter = bind(backend, details, modern, prepared, flow, initial);

    function start() {
      if (started || terminal) return;
      started = true;
      adapter.start();
    }
    function finish(kind, reply, cancel = false) {
      start();
      if (terminal) return; // A start listener can abort synchronously.
      terminal = kind;
      let result = reply.result;
      if (terminal === 'load') {
        try {
          if (reply.streamed && result?.loaded !== received) throw new Error('Incomplete response transfer');
          result = adapter.body(result, reply.streamed);
        } catch (error) {
          terminal = 'error';
          reply = { __proto__: null, error };
          result = null;
        }
      }
      if (cancel) prepared.cancelPreparation?.();
      adapter.release?.(cancel);
      if (id) {
        if (cancel) cancelRequest(id);
        else backend.forget(id);
      }
      const response = { __proto__: null, ...adapter.latest(), ...result, readyState: 4, context: details.context };
      if (terminal !== 'load') {
        Object.assign(response, { __proto__: null, status: 0, statusText: '', responseHeaders: '',
          error: describeError(reply.error ?? (terminal === 'timeout' ? 'Request timed out' : 'Request failed')) });
      }
      adapter.complete('on' + terminal, response, terminal === 'load');
    }
    function cancelRequest(key) {
      try { backend.cancel(key); } catch (error) { backend.fail(error); }
    }
    function fail(error, kind = 'error') {
      finish(kind, { __proto__: null, error }, true);
    }
    function abort() { fail(op === 'xhr' ? 'Request aborted' : 'Download aborted', 'abort'); }
    function receive(reply) {
      start();
      if (terminal) return;
      if (reply.aborted) return finish('abort', reply);
      if (reply.timeout) return finish('timeout', reply);
      if (S.own(reply, 'error')) return finish('error', reply);
      if (!reply.event) return finish('load', reply);
      try {
        if (reply.event === op + 'Data') {
          if (reply.offset < received) return;
          if (reply.offset !== received) throw new Error('Response chunk out of order');
          const bytes = S.fromBase64(reply.base64);
          received += bytes.length;
          adapter.chunk(bytes);
        } else {
          if (reply.sequence != null) {
            if (reply.sequence <= sequence) return;
            sequence = reply.sequence;
          }
          adapter.event(reply);
        }
      } catch (error) { fail(error); }
    }
    function send() {
      if (terminal) return;
      try { id = backend.request(op, data, receive); }
      catch (error) { fail(error); }
    }
    adapter.result.abort = abort;
    if (prepared.local) adapter.load();
    else prepared.submit(send, fail);
    Promise.resolve().then(start);
    return adapter.result;
  }
  return { __proto__: null, create, prepareRequest };
}
