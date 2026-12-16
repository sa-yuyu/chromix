// Android native-file adapter using VM's shared request callback/Promise core.
// File publication, queue cancellation and cumulative progress remain host-specific.
(S, android, requests) => {
  'use strict';
  const { Object, String, Number, Promise, Error, TypeError, URL, Uint8Array, Blob, TextEncoder, Math, location, atob, btoa } = S;
  const CHUNK_BYTES = 192 * 1024;
  const { requestInitError, prepareRequest } = android;
  const describeError = error => S.slice(String(error && error.message || error), 0, 240);
  const prepareDownload = details => {
    if (!('url' in details)) throw new TypeError('Download URL required');
    if (details.conflictAction && details.conflictAction !== 'uniquify') {
      throw new Error('overwrite/prompt conflict policies are not supported');
    }
    const name = String(details.name || details.url && details.url.name || '');
    if (!name || S.regex(/^\s+$/).test(name) || name === '.' || name === '..' || S.regex(/[\\/\x00-\x1f\x7f:*?"<>|]/).test(name)
        || S.encode(new TextEncoder(), name).length > 180) throw new Error('Invalid download filename');
    const blob = S.isBlob(details.url) ? details.url : null;
    let url, local = !!blob;
    if (!blob) {
      url = new URL(String(details.url), location.href);
      local = url.protocol === 'blob:' || url.protocol === 'data:';
      if (!local && !S.includes(S.array(['http:', 'https:']), url.protocol) || url.username || url.password)
        throw new Error('Only HTTP/HTTPS, blob and data downloads are supported');
      if (url.protocol === 'blob:' && url.origin !== new URL(location.href).origin)
        throw new Error('Blob download must belong to the current origin');
    }
    if (local) {
      const timeout = Number(details.timeout) || 0;
      if (!Number.isSafeInteger(timeout) || timeout < 0 || timeout > 2147483647) throw new Error('Invalid local download timeout');
      return { __proto__: null, local: true, data: { __proto__: null, name, timeout, saveAs: !!details.saveAs },
        load(controller) {
          return blob ? Promise.resolve(blob) : S.then(S.localFetch(url.href, { __proto__: null, signal: controller.signal }), S.responseBlob);
        }, needsFetch: !blob };
    }
    const prepared = prepareRequest({ __proto__: null, ...details, url: url.href, responseType: 'blob' });
    prepared.data.name = name;
    prepared.data.saveAs = !!details.saveAs;
    return prepared;
  };
  const download = (backend, details, modern) => {
    let prepared;
    try {
      prepared = prepareDownload(details);
    } catch (error) { return requestInitError(backend, details, error, modern); }
    const { data, preparation } = prepared;
    data.returnBody = !prepared.local && (modern || typeof details.onload === 'function' || typeof details.onloadend === 'function');
    let id, chunkId, localBlob, controller, timer, ready = false, offset = 0;
    let received = 0, parts = S.array([]);
    let finished = false, started = false, eventSequence = 0;
    let latest = { __proto__: null, loaded: 0, total: 0, lengthComputable: false, context: details.context,
      readyState: 1, status: 0, statusText: '', responseHeaders: '', response: null, responseText: null, responseXML: null };
    const callbacks = requests.createCallbacks(details, modern, backend.callbackError);
    const callback = (name, value) => {
      const fn = callbacks.cb[0][S.slice(name, 2)];
      if (fn) S.call(fn, undefined, S.publicObject(value));
    };
    const start = () => {
      if (finished || started) return;
      started = true; callback('onloadstart', { __proto__: null, ...latest });
    };
    const finish = (reply, aborted = false) => {
      if (finished) return;
      finished = true;
      if (timer) S.unschedule(timer);
      if (controller) controller.abort();
      if (chunkId) backend.forget(chunkId);
      if (id) backend.forget(id);
      let response = null;
      if (!reply.error) try {
        if (reply.streamed && received !== reply.result.loaded) throw new Error('Incomplete download response');
        if (prepared.local) response = S.blobSlice(localBlob, 0, S.blobSize(localBlob), 'application/octet-stream');
        else if (reply.streamed) response = new Blob(parts, { __proto__: null, type: 'application/octet-stream' });
      } catch (error) { reply = { __proto__: null, error: describeError(error) }; }
      parts = S.array([]); localBlob = null;
      const result = { __proto__: null, ...latest, ...reply.result, readyState: 4, response, context: details.context };
      if (reply.error) {
        Object.assign(result, { __proto__: null, error: 'not_succeeded', details: String(reply.error), status: 0, statusText: '', responseHeaders: '' });
        const event = aborted && typeof details.onabort === 'function' ? 'onabort'
          : reply.timeout && typeof details.ontimeout === 'function' ? 'ontimeout' : 'onerror';
        callback(event, result); callback('onloadend', result);
        if (!modern && typeof details[event] !== 'function') backend.fail(reply.error);
      } else {
        callback('onload', result); callback('onloadend', result);
      }
    };
    const receive = reply => {
      if (finished) return;
      start(); if (finished) return;
      if (reply.event === 'downloadData') {
        try {
          if (reply.offset < received) return;
          if (reply.offset !== received) throw new Error('Download response chunk out of order');
          const bytes = S.fromBase64(reply.base64);
          parts.push(bytes); received += bytes.length;
        } catch (error) { localFailure(error); }
        return;
      }
      if (reply.event === 'downloadSaving') {
        // Native code bounds picker/copy waits separately from the transfer timeout.
        if (timer) { S.unschedule(timer); timer = null; }
        return;
      }
      if (reply.event === 'downloadReady') {
        if (!prepared.local || ready) return;
        ready = true; nextChunk(); return;
      }
      if (reply.event === 'downloadProgress') {
        if (reply.sequence != null) {
          if (reply.sequence <= eventSequence) return;
          eventSequence = reply.sequence;
        }
        latest = { __proto__: null, ...latest, loaded: reply.loaded, total: Math.max(0, reply.total), lengthComputable: reply.total >= 0 };
        callback('onprogress', { __proto__: null, ...latest }); return;
      }
      finish(reply, !!reply.aborted);
    };
    const send = () => {
      if (finished) return;
      try { id = backend.request('download', data, receive); }
      catch (error) { start(); finish({ __proto__: null, error: describeError(error) }); }
    };
    const cancelNative = () => {
      prepared.cancelPreparation?.();
      for (const pending of S.iterate(S.array([chunkId, id]))) if (pending) {
        try { backend.cancel(pending); } catch (error) { backend.fail(error); }
      }
    };
    const localFailure = (error, timeout = false) => {
      if (finished) return;
      cancelNative(); start(); finish({ __proto__: null, error: describeError(error), timeout });
    };
    const nextChunk = () => {
      if (finished) return;
      const size = S.blobSize(localBlob), end = offset + CHUNK_BYTES < size ? offset + CHUNK_BYTES : size;
      Promise.resolve().then(() => {
        if (!finished) return S.blobBuffer(S.blobSlice(localBlob, offset, end));
      }).then(buffer => {
        if (finished) return;
        const bytes = new Uint8Array(buffer);
        if (bytes.length !== end - offset) throw new Error('Blob chunk length changed');
        let binary = '';
        for (let at = 0; at < bytes.length; at += 8192)
          binary += String.fromCharCode(...S.iterate(bytes.subarray(at, at + 8192)));
        const last = end === size;
        chunkId = backend.request('downloadChunk', { __proto__: null, transfer: id, offset, base64: btoa(binary), last }, reply => {
          chunkId = null;
          if (finished) return;
          if (reply.error) { localFailure(new Error(reply.error)); return; }
          offset = end;
          if (last && data.saveAs && timer) { S.unschedule(timer); timer = null; }
          if (!last) nextChunk();
        });
      }).catch(localFailure);
    };
    if (prepared.local) {
      if (data.timeout) timer = S.schedule(() => localFailure(new Error('Local download timed out'), true), data.timeout);
      Promise.resolve().then(() => {
        if (finished) return;
        if (prepared.needsFetch) controller = S.fetchController();
        return prepared.load(controller);
      }).then(blob => {
        if (finished) return;
        localBlob = blob;
        const size = S.blobSize(blob);
        if (!Number.isSafeInteger(size) || size < 0) throw new Error('Invalid Blob size');
        if (size > 256 * 1024 * 1024) throw new Error('Download exceeds 256 MiB');
        data.streamSize = size; data.mime = S.blobType(blob);
        send();
      }).catch(localFailure);
    } else if (preparation) Promise.resolve().then(() => { if (!finished) return preparation(); }).then(send,
      error => { start(); finish({ __proto__: null, error: describeError(error) }); });
    else send();
    Promise.resolve().then(start);
    const abort = () => {
      if (finished) return;
      start(); if (finished) return;
      cancelNative();
      finish({ __proto__: null, error: 'Download aborted' }, true);
    };
    callbacks.result.abort = abort;
    return callbacks.result;
  };
  return download;
}
