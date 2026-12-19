import { onRequestCreate as start, onRequestInitError } from './requests';
export { onRequestInitError };

const active = new S.Map();
host.abortRequest = id => active.get(id)?.();

// VM removes its private request record only on loadend. An open/header
// failure needs that cleanup without notifying an onloadend listener.
const releaseOnly = SafeSymbol();
function release(id, deliver) {
  deliver({ __proto__: null, id, type: 'loadend', data: { __proto__: null, [releaseOnly]: true } });
}

function request({ id, events }, transport, deliver) {
  if (transport.error) {
    Promise.resolve().then(() => {
      try { deliver({ __proto__: null, id, type: 'error', error: [transport.error] }); }
      finally { release(id, deliver); }
    });
    return;
  }
  let finished = false;
  const abort = transport.start((type, data, contentType, upload) => {
    if (!upload && type === 'loadend') {
      finished = true;
      active.delete(id);
    } else if (!events[upload ? 1 : 0][type]) return false;
    try {
      deliver({ __proto__: null, id, type, data, contentType, upload });
    } catch (error) { host.backend.callbackError(error); }
    return true;
  });
  if (!finished) active.set(id, abort);
}

// Only native Blob downloads need the object behind a URL. All HTTP options,
// body tags, response types and event subscriptions come from VM's HttpRequest.
export function onRequestCreate(opts, ctx, file) {
  if (!('url' in opts)) return start(opts, ctx, file);
  const blob = file && S.isBlob(opts.url) ? opts.url : null;
  if (blob) opts.url = '';
  const { onerror } = opts;
  if (opts.upload && typeof opts.upload === 'object') opts.upload = Object.assign(S.nullObject(), opts.upload);
  for (const group of S.iterate([opts, opts.upload])) {
    if (!group || typeof group !== 'object') continue;
    for (const key of S.iterate(Object.keys(group))) {
      const fn = group[key];
      if (S.startsWith(key, 'on') && typeof fn === 'function') group[key] = value => {
        if (!value[releaseOnly]) host.backend.invoke(fn, value);
      };
    }
  }
  const previous = host.pending;
  let failure;
  host.pending = (data, deliver) => {
    if (blob) data.url = blob;
    try { request(data, host.begin(data, ctx.async), deliver); }
    catch (error) {
      release(data.id, deliver);
      failure = { __proto__: null, error };
    }
  };
  let result;
  try { result = start(opts, ctx, file); }
  finally { host.pending = previous; }
  return failure ? onRequestInitError({ __proto__: null, onerror }, failure.error) : result;
}
