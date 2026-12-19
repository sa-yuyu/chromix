import { dumpValue as change } from './gm-values';
export { changeHooks, decodeValue } from './gm-values';

// UpdateValue encodes deletion and set(undefined) identically. Keep the grant
// from this invocation even when a listener performs a nested write.
export function dumpValue(ctx, add, values) {
  const previous = host.setting;
  const current = host.storages[ctx.id];
  host.storages[ctx.id] = host.storage.writable;
  host.setting = add;
  try { return change(ctx, add, values); }
  finally {
    host.setting = previous;
    host.storages[ctx.id] = current;
  }
}
