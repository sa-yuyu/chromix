// @noframes
// @inject-into content
// @run-at document-end
// @grant GM.download
// ==/UserScript==
(() => {
  const prefix = 'cx-' + location.pathname.split('/')[1] + '-';
  const body = '保存位置 中文 😀';
  const button = document.querySelector('button');
  let step = 0;
  const report = (stage, data = {}) => fetch('result', {method:'POST', body:JSON.stringify({stage, ...data})});
  button.onclick = async event => {
    if (!event.isTrusted || button.disabled || step > 1) return;
    button.disabled = true;
    const cancel = step++ === 1;
    const calls = [];
    let ok = false;
    try {
      let finish;
      const ended = new Promise(resolve => { finish = resolve; });
      const task = GM.download({
        saveAs:true, name:prefix + (cancel ? 'cancel.txt' : 'save.txt'),
        url:cancel ? 'data:text/plain,cancel' : new Blob([body], {type:'text/plain'}),
        onload() { calls.push('load'); }, onloadend() { calls.push('end'); finish(); },
        onabort(e) { calls.push('abort'); ok = cancel && e.details === '已取消保存'; }, onerror() { calls.push('error'); }
      });
      if (cancel) {
        let settled = false;
        task.then(() => { settled = true; }, () => { settled = true; });
        await ended;
        await Promise.resolve();
        ok = ok && !settled;
      } else {
        const result = await task;
        ok = result.url.startsWith('content://') && result.loaded === new TextEncoder().encode(body).length;
      }
    } catch (error) {
      ok = false;
    }
    await report(cancel ? 'cancel' : 'save', {ok, calls});
    if (!cancel) button.disabled = false;
    else await report('done', {calls});
  };
  button.disabled = false;
  requestAnimationFrame(() => requestAnimationFrame(() => report('ready')));
})();
