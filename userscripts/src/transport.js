import { onRequestCreate as start, onRequestInitError } from './requests';
export { onRequestInitError };

// Preserve the body and Android transport options which the extension wire drops.
// Preparation can fail synchronously, before upstream allocates a request ID.
export function onRequestCreate(opts, ctx, file) {
  if (!('url' in opts)) return start(opts, ctx, file);
  let prepared;
  try { prepared = host.prepare(opts, ctx.async, file); }
  catch (error) { return onRequestInitError(opts, error); }
  const previous = host.pending;
  host.pending = prepared;
  try { return start(opts, ctx, file); }
  finally { host.pending = previous; }
}
