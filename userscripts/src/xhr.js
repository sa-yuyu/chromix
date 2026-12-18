// Convert Android response snapshots and streamed bytes to VM request events.
(S, transfer) => {
  'use strict';
  const { String, Error, Uint8Array, Blob, TextEncoder } = S;
  const xhr = transfer.create('xhr', transfer.prepareRequest, (backend, details, modern, prepared, flow, initial, deliver) => {
    const { data, type } = prepared;
    function decodeBinary(raw, kind, mime) {
      if (typeof raw !== 'string') {
        if (kind === 'blob') return new Blob(raw, { __proto__: null, type: mime });
        let size = 0; for (const part of S.iterate(raw)) size += part.length;
        const joined = new Uint8Array(size); let offset = 0;
        for (const part of S.iterate(raw)) { joined.set(part, offset); offset += part.length; }
        return joined.buffer;
      }
      const bytes = S.fromBase64(raw);
      return kind === 'blob' ? new Blob(S.array([bytes]), { __proto__: null, type: mime }) : bytes.buffer;
    }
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
    // VM caches a typed response after the first getter. Even an empty delta
    // would replace that cache. Send the first body (including empty) once,
    // then only new text. Events without a listener do not consume bytes.
    let deliveredLength = -1;
    const dispatch = (event, response, available = false, upload = false) => {
      const result = { __proto__: null, ...response };
      const mime = response.mime || '';
      const raw = streamResponse ? responseStream : binaryResponse ? result.base64 : result.responseText;
      delete result.base64; delete result.response; delete result.bodyStream;
      if (!available || raw == null) return deliver(event, result, mime, upload);
      if (streamResponse || binaryResponse) {
        if (deliveredLength < 0) result.response = streamResponse ? raw : decodeBinary(raw, type, mime);
        if (deliver(event, result, mime, upload)) deliveredLength = 0;
        return;
      }
      if (raw.length > deliveredLength) result.response = deliveredLength < 0 ? raw : S.slice(raw, deliveredLength);
      if (deliver(event, result, mime, upload)) deliveredLength = raw.length;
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
      binaryParts = S.array([]); text = ''; decoder = null;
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
    return { __proto__: null, start, body, chunk, event, complete, latest: () => latest };
  });
  return xhr;
}
