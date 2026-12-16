// Deliberately no user IIFE: both @require and this source use top-level await.
try {
  executionOrder.push('script-start');
  const scope = this === window && window === globalThis && self === window
    && typeof define === 'undefined' && typeof module === 'undefined' && typeof exports === 'undefined';
  await GM.setValue('__await_roundtrip', dependencyValue + 1);
  const value = await GM.getValue('__await_roundtrip');
  executionOrder.push('script-end');
  const ok = scope && value === 42 && GM_info.script.topLevelAwait === true
    && GM_info.injectInto === __REALM__
    && executionOrder.join(',') === 'require-start,require-end,script-start,script-end'
    && typeof document.defaultView.executionOrder === 'undefined';
  await record({ ok, message: ok
    ? '依赖和正文按序 await，原生存储往返成功，全局包装保持一致'
    : 'await 顺序、原生存储或全局包装不符合预期' });
} catch (error) {
  await record({ ok: false, message: String(error.message || error) });
}
