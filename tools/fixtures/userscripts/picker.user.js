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
      const result = await GM.download({
        saveAs:true, name:prefix + (cancel ? 'cancel.txt' : 'save.txt'),
        url:cancel ? 'data:text/plain,cancel' : new Blob([body], {type:'text/plain'}),
        onload() { calls.push('load'); }, onloadend() { calls.push('end'); },
        onabort() { calls.push('abort'); }, onerror() { calls.push('error'); }
      });
      ok = !cancel && result.url.startsWith('content://') && result.loaded === new TextEncoder().encode(body).length;
    } catch (error) {
      ok = cancel && error.details === '已取消保存';
    }
    await report(cancel ? 'cancel' : 'save', {ok, calls});
    if (!cancel) button.disabled = false;
    else await report('done', {calls});
  };
  button.disabled = false;
  requestAnimationFrame(() => requestAnimationFrame(() => report('ready')));
})();
