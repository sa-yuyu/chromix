import { onRequestCreate as start, onRequestInitError } from './requests';
export { onRequestInitError };

const active = new S.Map();
host.abortRequest = id => active.get(id)?.();

function prepare(options, modern, file) {
  // Snapshot native transport fields once. The host owns binary conversion
  // and streaming. Upstream owns callback selection and promise settlement.
  const begin = host.begin(options, modern, file);
  if (options.upload && typeof options.upload === 'object') options.upload = Object.assign(S.nullObject(), options.upload);
  const stream = options.responseType === 'stream';
  if (stream) options.responseType = 'blob';
  options.data = undefined;
  for (const group of S.iterate([options, options.upload])) {
    if (!group || typeof group !== 'object') continue;
    for (const key of S.iterate(Object.keys(group))) {
      const fn = group[key];
      if (S.startsWith(key, 'on') && typeof fn === 'function') group[key] = value => host.backend.invoke(fn, value);
    }
  }
  return begin;
}

function request({ id, events }, begin, deliver) {
  let finished = false;
  const abort = begin((type, data, contentType, upload) => {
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

// Preserve the body and Android transport options which the extension wire drops.
// Preparation can fail synchronously, before upstream allocates a request ID.
export function onRequestCreate(opts, ctx, file) {
  if (!('url' in opts)) return start(opts, ctx, file);
  let prepared;
  try { prepared = prepare(opts, ctx.async, file); }
  catch (error) { return onRequestInitError(opts, error); }
  const previous = host.pending;
  host.pending = (data, deliver) => request(data, prepared, deliver);
  try { return start(opts, ctx, file); }
  finally { host.pending = previous; }
}
