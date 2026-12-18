// Android native-file adapter using VM's shared request callback/Promise core.
// File publication, queue cancellation and cumulative progress remain host-specific.
(S, transfer, requests) => {
  'use strict';
  const { String, Number, Promise, Error, URL, Uint8Array, Blob, TextEncoder, Math, location, btoa } = S;
  const CHUNK_BYTES = 192 * 1024;
  const prepareDownload = details => {
    if (details.name != null && typeof details.name !== 'string') throw new Error('Parameter "name" must be a string.');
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
      const { timeout } = details;
      return { __proto__: null, local: true, data: { __proto__: null, name, timeout, saveAs: !!details.saveAs },
        load(controller) {
          return blob ? Promise.resolve(blob) : S.then(S.localFetch(url.href, { __proto__: null, signal: controller.signal }), S.responseBlob);
        }, needsFetch: !blob };
    }
    details.responseType = 'blob';
    details.overrideMimeType = 'application/octet-stream';
    const prepared = transfer.prepareRequest(details, url);
    prepared.data.name = name;
    prepared.data.saveAs = !!details.saveAs;
    return prepared;
  };

  return transfer.create('download', prepareDownload, (backend, details, modern, prepared, flow, initial) => {
    const { data } = prepared;
    data.returnBody = !prepared.local && (modern || typeof details.onload === 'function' || typeof details.onloadend === 'function');
    let chunkId, localBlob, controller, timer, ready = false, offset = 0;
    let parts = S.array([]);
    let latest = { __proto__: null, ...initial, responseText: null };
    const callbacks = requests.createCallbacks(details, modern, backend.invoke);
    const callback = (name, value) => {
      const fn = callbacks.cb[0][S.slice(name, 2)];
      if (fn) S.call(fn, undefined, S.publicObject(value));
    };
    const start = () => callback('onloadstart', { __proto__: null, ...latest });
    const body = (result, streamed) => {
      const type = 'application/octet-stream';
      const response = prepared.local ? S.blobSlice(localBlob, 0, S.blobSize(localBlob), type)
        : streamed ? new Blob(parts, { __proto__: null, type }) : null;
      return { __proto__: null, ...result, response };
    };
    const complete = (event, result, success) => {
      if (!success) {
        result.details = result.error;
        result.error = 'not_succeeded';
        if (typeof details[event] !== 'function') event = 'onerror';
      }
      callback(event, result);
      callback('onloadend', result);
      if (!success && !modern && typeof details[event] !== 'function') backend.fail(result.details);
    };
    const clearTimer = () => {
      if (timer != null) { S.unschedule(timer); timer = null; }
    };
    const release = cancel => {
      clearTimer();
      if (controller) controller.abort();
      if (chunkId) {
        if (cancel) flow.cancelRequest(chunkId);
        else backend.forget(chunkId);
      }
      parts = S.array([]); localBlob = null;
    };
    const event = reply => {
      if (reply.event === 'downloadSaving') {
        // The host bounds the picker and file copy separately from the transfer.
        clearTimer();
      } else if (reply.event === 'downloadReady') {
        if (!prepared.local || ready) return;
        ready = true; nextChunk();
      } else if (reply.event === 'downloadProgress') {
        latest = { __proto__: null, ...latest, loaded: reply.loaded, total: Math.max(0, reply.total), lengthComputable: reply.total >= 0 };
        callback('onprogress', { __proto__: null, ...latest });
      }
    };
    const nextChunk = () => {
      if (flow.finished) return;
      const size = S.blobSize(localBlob), end = offset + CHUNK_BYTES < size ? offset + CHUNK_BYTES : size;
      Promise.resolve().then(() => {
        if (!flow.finished) return S.blobBuffer(S.blobSlice(localBlob, offset, end));
      }).then(buffer => {
        if (flow.finished) return;
        const bytes = new Uint8Array(buffer);
        if (bytes.length !== end - offset) throw new Error('Blob chunk length changed');
        let binary = '';
        for (let at = 0; at < bytes.length; at += 8192)
          binary += String.fromCharCode(...S.iterate(bytes.subarray(at, at + 8192)));
        const last = end === size;
        chunkId = backend.request('downloadChunk', { __proto__: null, transfer: flow.id, offset, base64: btoa(binary), last }, reply => {
          chunkId = null;
          if (flow.finished) return;
          if (S.own(reply, 'error')) { flow.fail(reply.error); return; }
          offset = end;
          if (last && data.saveAs) clearTimer();
          if (!last) nextChunk();
        });
      }).catch(flow.fail);
    };
    const load = () => {
      if (data.timeout) timer = S.schedule(() => flow.fail('Local download timed out', 'timeout'), data.timeout);
      Promise.resolve().then(() => {
        if (flow.finished) return;
        if (prepared.needsFetch) controller = S.fetchController();
        return prepared.load(controller);
      }).then(blob => {
        if (flow.finished) return;
        localBlob = blob;
        const size = S.blobSize(blob);
        if (!Number.isSafeInteger(size) || size < 0) throw new Error('Invalid Blob size');
        if (size > 256 * 1024 * 1024) throw new Error('Download exceeds 256 MiB');
        data.streamSize = size; data.mime = S.blobType(blob);
        flow.send();
      }).catch(flow.fail);
    };
    return { __proto__: null, result: callbacks.result, start, body, event, complete, release, load,
      chunk: bytes => parts.push(bytes), latest: () => latest };
  });
}
