// Shared Android transport for GM requests and downloads. Only the adapters
// interpret XHR response types and the native file publication protocol.
(S, bodyLimit) => {
  'use strict';
  const { Object, Array, Promise, String, Number, Boolean, Error, TypeError, URL, Uint8Array,
    FormData, Response, TextEncoder, location, btoa } = S;
  // Rejection reasons can be arbitrary values, including objects that cannot be stringified.
  const describeError = error => {
    try {
      const message = S.slice(String(error && error.message || error), 0, 240);
      if (message) return message;
    } catch (_) {}
    return 'Request failed';
  };
  function networkOptions(details) {
    let method = String(details.method || 'GET');
    const upperMethod = S.toUpperCase(method);
    if (!S.regex(/^[!#$%&'*+.^_`|~0-9A-Za-z-]+$/).test(method)
        || S.includes(S.array(['CONNECT', 'TRACE', 'TRACK']), upperMethod)) return { __proto__: null, error: 'Invalid request method' };
    if (S.includes(S.array(['DELETE', 'GET', 'HEAD', 'OPTIONS', 'POST', 'PUT']), upperMethod)) method = upperMethod;
    const anonymous = Boolean(details.anonymous);
    const mime = details.overrideMimeType == null ? '' : String(details.overrideMimeType);
    if (mime.length > 256 || S.regex(/[\r\n]/).test(mime)) throw new Error('Invalid overrideMimeType');
    if (details.user != null || details.password != null) {
      details.user = details.user == null ? '' : String(details.user);
      details.password = details.password == null ? '' : String(details.password);
      if (S.includes(details.user, ':') || S.regex(/\0/).test(details.user + details.password)
          || S.encode(new TextEncoder(), details.user + details.password).length > 4096)
        throw new Error('Invalid HTTP credentials or exceeds 4 KiB');
    }
    return { __proto__: null, method, anonymous, overrideMimeType: mime };
  }

  const INLINE_BYTES = 192 * 1024;
  const encodeChunk = bytes => {
    if (S.toBase64) return S.toBase64(bytes);
    let raw = '';
    for (let offset = 0; offset < bytes.length; offset += 8192)
      raw += String.fromCharCode(...S.iterate(bytes.subarray(offset, offset + 8192)));
    return btoa(raw);
  };

  const blobReader = blob => (offset, length, binary = false) =>
    S.then(S.blobBuffer(S.blobSlice(blob, offset, offset + length)),
      buffer => binary ? buffer : encodeChunk(new Uint8Array(buffer)));

  const prepareRequest = (details, url = new URL(String(details.url), location.href)) => {
    const started = S.now();
    const options = networkOptions(details);
    if (options.error) return options;
    const { method, anonymous, overrideMimeType: mime } = options;
    const { responseType: type, events } = details;
    const headers = Object.create(null);
    for (const [key, value] of S.iterate(Object.entries(details.headers || { __proto__: null }))) {
      const text = String(value);
      if (!S.regex(/^[!#$%&'*+.^_`|~0-9A-Za-z-]+$/).test(key) || S.regex(/[\0\r\n]/).test(text))
        return { __proto__: null, error: 'Invalid request header' };
      headers[key] = text;
    }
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
    if (anonymous) for (const key of S.iterate(Object.keys(headers))) if (S.regex(/^cookie2?$/i).test(key)) delete headers[key];
    const data = { __proto__: null, url: url.href, method, headers, timeout: details.timeout, overrideMimeType: mime,
      anonymous, progress: !!(events[0].progress || events[0].readystatechange),
      upload: Object.keys(events[1]).length > 0 };
    if (details.user != null) { data.user = details.user; data.password = details.password; }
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
    // Keep a replayable snapshot in the renderer. The network writer pulls only
    // the range it can consume, including on a 307/308 redirect or auth retry.
    let upload;
    const setUpload = blob => {
      data.uploadSize = S.blobSize(blob);
      upload = blobReader(blob);
    };
    const encodeBytes = bytes => {
      checkSize(S.byteLength(bytes));
      if (bytes.length > INLINE_BYTES) setUpload(new S.Blob(S.array([bytes])));
      else data.body = encodeChunk(bytes);
    };
    const encodeText = value => {
      checkSize(value.length);
      if (value.length > INLINE_BYTES) {
        const blob = new S.Blob(S.array([value]));
        checkSize(S.blobSize(blob));
        setUpload(blob);
      } else if (S.byteLength(textBytes(value)) > INLINE_BYTES) setUpload(new S.Blob(S.array([value])));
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
      // Verify unknown lengths before opening HTTP. Coalesce tiny chunks and
      // snapshot mutable input before requesting the next piece of the stream.
      const parts = S.array([]);
      let buffer, used = 0, size = 0;
      for (;;) {
        const item = await S.streamRead(reader);
        if (settled || deadline && S.now() >= deadline) return;
        if (item.done) break;
        if (!S.isBytes(item.value)) throw new TypeError('ReadableStream chunks must be Uint8Array');
        const bytes = S.viewBytes(item.value);
        size += bytes.length;
        checkSize(size);
        for (let offset = 0; offset < bytes.length;) {
          if (!buffer) buffer = new Uint8Array(INLINE_BYTES);
          const part = bytes.subarray(offset, offset + INLINE_BYTES - used);
          buffer.set(part, used);
          offset += part.length;
          used += part.length;
          if (used === INLINE_BYTES) {
            parts.push(new S.Blob(S.array([buffer])));
            used = 0;
          }
        }
      }
      S.streamRelease(reader);
      reader = null;
      if (!parts.length) data.body = used ? encodeChunk(buffer.subarray(0, used)) : '';
      else {
        if (used) parts.push(buffer.subarray(0, used));
        setUpload(new S.Blob(parts));
      }
    };
    // requests.js emits [], [text], [encoded, 'usp'], [entries, 'fd'] or [object, 'bin'].
    const body = details.data[0], format = details.data[1];
    // Chrome VM rejects an empty FormData during message transfer, even for GET/HEAD.
    if (format === 'fd' && !body.length) return { __proto__: null,
      error: "Failed to execute 'postMessage' on 'Client': FormData object could not be cloned." };
    if (body != null && !S.includes(S.array(['GET', 'HEAD']), data.method)) {
      if (format === 'usp') {
        encodeText(body);
        setContentType('application/x-www-form-urlencoded;charset=UTF-8');
      } else if (format === 'fd') {
        let size = 0;
        const copy = new FormData();
        for (const [name, value] of S.iterate(body)) {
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
      } else if (S.isBuffer(body) || S.isView(body)) {
        encodeBytes(S.isBuffer(body) ? new Uint8Array(body) : S.viewBytes(body));
      } else if (S.isBlob(body)) {
        checkSize(S.blobSize(body)); setContentType(S.blobType(body));
        if (S.blobSize(body) > INLINE_BYTES) setUpload(body);
        else preparation = () => S.then(S.blobBuffer(body), value => { if (!settled) encodeBytes(new Uint8Array(value)); });
      } else if (S.isStream(body)) {
        preparation = () => S.then(readBody(body), () => {});
      } else {
        encodeText(String(body));
        setContentType('text/plain;charset=UTF-8');
      }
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
    return { __proto__: null, data, submit, cancelPreparation, type, get upload() { return upload; }, releaseUpload() { upload = null; } };
  };

  function create(op, prepare, bind) {
    return (backend, details, modern) => {
      if (!details.url) return { __proto__: null, error: 'Invalid request URL' };
      const timeout = Number(details.timeout);
      details.timeout = timeout >= 2147483647 ? 2147483647 : timeout > 0 ? timeout | 0 : 0;
      const prepared = prepare(details);
      if (prepared.error) return prepared;
      return { __proto__: null, start: receive => run(backend, op, details, modern, prepared, bind, receive) };
    };
  }

  function run(backend, op, details, modern, prepared, bind, dispatch) {
    const { data } = prepared;
    let id, terminal, started = false, sequence = 0, received = 0;
    const initial = { __proto__: null, readyState: 1, status: 0, statusText: '', responseHeaders: '',
      response: null, responseXML: null, loaded: 0, total: 0, lengthComputable: false };
    const flow = { __proto__: null, send, fail,
      get finished() { return !!terminal; }, get received() { return received; } };
    const adapter = bind(backend, details, modern, prepared, flow, initial, dispatch);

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
      prepared.releaseUpload?.();
      adapter.release?.(cancel);
      if (id) {
        if (cancel) cancelRequest(id);
        else backend.forget(id);
      }
      const response = { __proto__: null, ...adapter.latest(), ...result, readyState: 4 };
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
        if (op === 'xhr' && reply.event === 'xhrData') {
          if (reply.offset < received) return;
          if (reply.offset !== received) throw new Error('Response chunk out of order');
          const bytes = reply.binary || S.fromBase64(reply.base64);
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
      try { id = backend.request(op, data, receive, prepared.upload); }
      catch (error) { fail(error); }
    }
    if (prepared.local) adapter.load();
    else prepared.submit(send, fail);
    Promise.resolve().then(start);
    return abort;
  }
  return { __proto__: null, create, prepareRequest, blobReader };
}
