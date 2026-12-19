// Private body transport. Authority, metadata and terminal callbacks stay on CDP.
(S, pending, uploads) => {
  'use strict';
  const { global, call, array, Map, Set, String, Uint8Array } = S;
  const Channel = global.MessageChannel;
  if (!Channel || !global.MessagePort || !global.MessageEvent) return null;
  const first = S.descriptor(Channel.prototype, 'port1').get;
  const second = S.descriptor(Channel.prototype, 'port2').get;
  const proto = global.MessagePort.prototype;
  const post = proto.postMessage, start = proto.start, close = proto.close;
  const event = global.MessageEvent.prototype;
  const data = S.descriptor(event, 'data').get, ports = S.descriptor(event, 'ports').get;
  const source = S.descriptor(event, 'source').get;
  const length = S.descriptor(global.ArrayBuffer.prototype, 'byteLength').get;
  const View = global.DataView, get = View.prototype.getInt32, put = View.prototype.setInt32;
  const HEADER = 20, CHUNK = 384 * 1024, FILE_CHUNK = 4 * 1024 * 1024;
  const headers = new Set();
  let current, streams = new Map();

  function retire(c) {
    if (!c || current !== c) return;
    current = null;
    S.unschedule(c.timer);
    S.off(global, 'message', c.accept, true);
    S.off(global, 'pagehide', c.leave, true);
    if (c.port) call(close, c.port);
    streams = new Map();
  }

  function send(c, id, seq, value, body) {
    const header = new Uint8Array(12).buffer, view = new View(header);
    call(put, view, 0, id);
    call(put, view, 4, seq);
    call(put, view, 8, value);
    // Keep the posts adjacent. Reads for different operations may finish out of order.
    call(post, c.port, header, array([header]));
    if (body) call(post, c.port, body, array([body]));
  }

  function receive(c, buffer) {
    const size = call(length, buffer);
    if (!c.ready) {
      if (size !== c.ack.length) return retire(c);
      const bytes = new Uint8Array(buffer);
      for (let i = 0; i < size; ++i) if (bytes[i] !== S.charCodeAt(c.ack, i)) return retire(c);
      c.ready = true;
      c.ack = null;
      S.unschedule(c.timer);
      return;
    }
    if (size < HEADER || size > HEADER + CHUNK) return retire(c);
    const view = new View(buffer);
    const number = call(get, view, 0), seq = call(get, view, 4);
    // Java writes a big-endian long. Keep the low word unsigned across 2 GiB.
    const offset = call(get, view, 8) * 0x100000000 + (call(get, view, 12) >>> 0);
    const signed = call(get, view, 16);
    const id = String(number), done = pending.get(id);
    if (!done) return;
    let stream = streams.get(id);
    if (!stream) {
      stream = { __proto__: null, seq: 0, received: 0, waiting: null };
      streams.set(id, stream);
    }
    if (number <= 0 || !signed || offset < 0 || seq !== (stream.seq === 0x7fffffff ? 1 : stream.seq + 1) || stream.waiting) return retire(c);
    stream.seq = seq;
    const valid = () => current === c && pending.get(id) === done && streams.get(id) === stream;
    if (signed < 0) {
      const input = uploads.get(id);
      // Redirects and authentication can rewind a replayable upload.
      if (!input || size !== HEADER || signed < -(input.localFile ? FILE_CHUNK : CHUNK)
          || offset > input.size + signed) return retire(c);
      S.then(input.read(offset, -signed, true), bytes => {
        if (!valid()) return;
        try {
          if (call(length, bytes) !== -signed) return retire(c);
          send(c, number, seq, signed, bytes);
        } catch (_) { retire(c); }
      }, () => retire(c));
      return;
    }
    if (size !== HEADER + signed || offset !== stream.received || offset + signed > 67108864) return retire(c);
    const deliver = () => {
      if (!valid()) return;
      stream.waiting = null;
      try {
        done({ __proto__: null, id, event: 'xhrData', more: true, offset, binary: new Uint8Array(buffer, HEADER) });
        stream.received += signed;
        if (valid()) send(c, number, seq, stream.received);
      } catch (_) { retire(c); }
    };
    if (headers.has(id)) deliver();
    else stream.waiting = deliver;
  }

  return { __proto__: null,
    prepare(offer, proof, ack) {
      retire(current);
      const c = current = { __proto__: null, ready: false, ack, port: null };
      c.accept = e => {
        if (current !== c || c.port || !e.isTrusted || call(source, e) !== null || call(data, e) !== offer) return;
        try {
          const incoming = call(ports, e);
          if (incoming.length !== 1) return;
          S.off(global, 'message', c.accept, true);
          const pair = new Channel();
          c.port = call(first, pair);
          S.on(c.port, 'message', message => {
            if (current !== c) return;
            try { receive(c, call(data, message)); } catch (_) { retire(c); }
          });
          S.on(c.port, 'messageerror', c.leave);
          call(start, c.port);
          const bytes = new Uint8Array(proof.length);
          for (let i = 0; i < proof.length; ++i) bytes[i] = S.charCodeAt(proof, i);
          call(post, incoming[0], bytes.buffer, array([bytes.buffer, call(second, pair)]));
        } catch (_) { retire(c); }
      };
      c.leave = () => retire(c);
      c.timer = S.schedule(c.leave, 2500);
      S.listen('pagehide', c.leave, true);
      S.listen('message', c.accept, true);
      return true;
    },
    headers(id) {
      if (!pending.has(id)) return;
      headers.add(id);
      streams.get(id)?.waiting?.();
    },
    forget(id) { headers.delete(id); streams.delete(id); },
  };
}
