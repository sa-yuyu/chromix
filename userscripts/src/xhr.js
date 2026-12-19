// Convert Android response snapshots and streamed bytes to VM request events.
(S, transfer) => {
  'use strict';
  const { Uint8Array, Blob } = S;
  const xhr = transfer.create('xhr', transfer.prepareRequest, (backend, details, modern, prepared, flow, initial, deliver) => {
    const { data, type } = prepared;
    function decodeBinary(raw, kind, mime) {
      if (S.isBuffer(raw)) return raw;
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
    const binaryResponse = type === 'blob' || type === 'arraybuffer';
    let streaming = false, decoder;
    let target, binaryParts = S.array([]), text = '';
    let uploadStarted = false, uploadDone = false, uploadLoaded = 0, uploadTotal = 0;
    let latest = { __proto__: null, ...initial, responseText: '', finalUrl: data.url };
    // VM caches a typed response after the first getter. Even an empty delta
    // would replace that cache. Send the first body (including empty) once,
    // then only new text. Events without a listener do not consume bytes.
    let deliveredLength = -1;
    const dispatch = (event, response, available = false, upload = false) => {
      const result = { __proto__: null, ...response };
      const mime = response.mime || '';
      const raw = binaryResponse ? result.base64 : result.responseText;
      delete result.base64; delete result.response; delete result.bodyStream; delete result.mime;
      if (!available || raw == null) return deliver(event, result, mime, upload);
      if (binaryResponse) {
        if (deliveredLength < 0) result.response = decodeBinary(raw, type, mime);
        if (deliver(event, result, mime, upload)) deliveredLength = 0;
        return;
      }
      if (raw.length > deliveredLength) result.response = deliveredLength < 0 ? raw : S.slice(raw, deliveredLength);
      if (deliver(event, result, mime, upload)) deliveredLength = raw.length;
    };
    const emit = (name, value, available = false) => dispatch(S.slice(name, 2), value, available);
    const uploadEvent = name => dispatch(S.slice(name, 2), { __proto__: null,
      loaded: uploadLoaded, total: uploadTotal, lengthComputable: true }, false, true);
    const start = () => emit('onloadstart', { __proto__: null, ...latest });
    let finalProgress = false;
    const body = (result, streamed) => {
      if (streamed) {
        if (decoder) text += S.decodeText(decoder);
        if (target && target.length !== flow.received) throw new S.Error('Incomplete ArrayBuffer');
        return { __proto__: null, ...result,
          ...(binaryResponse ? { __proto__: null, base64: target ? target.buffer : binaryParts } : { __proto__: null, responseText: text }) };
      }
      return result;
    };
    const complete = (event, response, success) => {
      if (!success) response.responseText = '';
      if (uploadStarted && !uploadDone) { uploadDone = true; uploadEvent(event); uploadEvent('onloadend'); }
      emit('onreadystatechange', response, success);
      if (success && finalProgress) emit('onprogress', response, true);
      emit(event, response, success); emit('onloadend', response, success);
      target = null; binaryParts = S.array([]); text = ''; decoder = null;
    };
    const chunk = bytes => {
      streaming = true;
      if (binaryResponse) {
        // Only allocate after the first byte. Unknown lengths still use parts.
        if (type === 'arraybuffer' && latest.lengthComputable) {
          if (!target) target = new Uint8Array(latest.total);
          target.set(bytes, flow.received - bytes.length);
        } else binaryParts.push(bytes);
      } else {
        if (!decoder) {
          const match = S.regex(/charset\s*=\s*["']?([^;"'\s]+)/i).exec(latest.mime || '');
          try { decoder = S.textDecoder(match ? match[1] : 'utf-8'); } catch (_) { decoder = S.textDecoder('utf-8'); }
        }
        // Each event keeps its immutable prefix. Append only the newly decoded text.
        text += S.decodeText(decoder, bytes, { __proto__: null, stream: true });
      }
      latest = { __proto__: null, ...latest, readyState: 3, loaded: flow.received };
      // For a known final chunk, VM reports progress on the completed response.
      // Intermediate chunks still expose immutable prefixes while loading.
      finalProgress = data.progress && latest.lengthComputable && latest.loaded === latest.total;
      if (data.progress && !finalProgress) {
        const response = { __proto__: null, ...latest, responseText: text };
        emit('onreadystatechange', response, !binaryResponse);
        if (!flow.finished) emit('onprogress', response, !binaryResponse);
      }
    };
    const event = reply => {
      if (reply.event !== 'xhrEvent') return;
      if (reply.phase === 'upload') {
        uploadLoaded = reply.loaded; uploadTotal = reply.total;
        if (!uploadStarted) { uploadStarted = true; uploadEvent('onloadstart'); }
        if (flow.finished || !uploadLoaded && uploadTotal > 0) return;
        uploadEvent('onprogress');
        if (flow.finished) return;
        if (reply.loaded === reply.total) { uploadDone = true; uploadEvent('onload'); uploadEvent('onloadend'); }
        return;
      }
      streaming ||= !!reply.result?.bodyStream;
      latest = { __proto__: null, ...latest, ...reply.result, readyState: reply.phase === 'headers' ? 2 : 3 };
      if (streaming && reply.phase === 'progress') return; // Body chunks drive renderer-visible progress.
      const response = { __proto__: null, ...latest };
      emit('onreadystatechange', response, reply.phase === 'progress');
      if (!flow.finished && reply.phase === 'progress') emit('onprogress', response, true);
      return;
    };
    return { __proto__: null, start, body, chunk, event, complete, latest: () => latest };
  });
  return xhr;
}
