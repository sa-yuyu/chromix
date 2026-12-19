// Android native-file adapter using VM's shared request callback/Promise core.
// File publication, queue cancellation and cumulative progress remain host-specific.
(S, transfer) => {
  'use strict';
  const { String, Number, Promise, Error, URL, TextEncoder, Math, location } = S;
  const prepareDownload = details => {
    if (details.conflictAction && details.conflictAction !== 'uniquify') {
      throw new Error('overwrite/prompt conflict policies are not supported');
    }
    const name = details.fileName;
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
      return { __proto__: null, local: true, data: { __proto__: null, name, timeout, saveAs: !!details.saveAs,
          progress: !!details.events[0].progress },
        load(controller) {
          return blob ? Promise.resolve(blob) : S.then(S.localFetch(url.href, { __proto__: null, signal: controller.signal }), S.responseBlob);
        }, needsFetch: !blob };
    }
    const prepared = transfer.prepareRequest(details, url);
    if (prepared.error) return prepared;
    prepared.data.name = name;
    prepared.data.saveAs = !!details.saveAs;
    return prepared;
  };

  return transfer.create('download', prepareDownload, (backend, details, modern, prepared, flow, initial, deliver) => {
    const { data } = prepared;
    let localBlob, controller, timer;
    let latest = { __proto__: null, ...initial, responseText: null };
    const callback = (name, value) => deliver(S.slice(name, 2), { __proto__: null, ...value }, 'application/octet-stream', false);
    const start = () => callback('onloadstart', { __proto__: null, ...latest });
    const body = result => {
      if (!prepared.local) return result;
      const response = S.blobSlice(localBlob, 0, S.blobSize(localBlob), 'application/octet-stream');
      return { __proto__: null, ...result, response };
    };
    const complete = (event, result, success) => {
      if (!success) {
        result.details = result.error;
        result.error = 'not_succeeded';
      }
      callback(event, result);
      callback('onloadend', result);
      if (!success && !modern && !details.events[0][S.slice(event, 2)]) backend.fail(result.details);
    };
    const clearTimer = () => {
      if (timer != null) { S.unschedule(timer); timer = null; }
    };
    const release = () => {
      clearTimer();
      if (controller) controller.abort();
      if (prepared.local) prepared.upload = null;
      localBlob = null;
    };
    const event = reply => {
      if (reply.event === 'downloadSaving') {
        // The host bounds the picker and file copy separately from the transfer.
        clearTimer();
      } else if (reply.event === 'downloadProgress') {
        latest = { __proto__: null, ...latest, loaded: reply.loaded, total: Math.max(0, reply.total), lengthComputable: reply.total >= 0 };
        callback('onprogress', { __proto__: null, ...latest });
      }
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
        prepared.upload = transfer.blobReader(blob);
        flow.send();
      }).catch(flow.fail);
    };
    return { __proto__: null, start, body, event, complete, release, load,
      latest: () => latest };
  });
}
