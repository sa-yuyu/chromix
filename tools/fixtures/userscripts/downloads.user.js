// @noframes
// @inject-into content
// @run-at document-end
// @grant GM.download
// @grant GM_download
// @connect 127.0.0.1
// ==/UserScript==
(async () => {
__CHECK__
  const root = new URL('./', location.href).href;
  const downloadPrefix = 'cx-' + new URL(root).pathname.split('/').at(-2);
  const downloadWithProgress =
// Bound both transfer progress and the final Blob verification.
(options, verify) => new Promise((resolve, reject) => {
  const started = performance.now();
  let progressed = started, loaded = 0, total = 0, phase = '下载及响应回传';
  let task, timer, settled = false;
  const finish = (ok, value) => {
    if (settled) return;
    settled = true; clearTimeout(timer);
    if (ok) resolve(value); else reject(value);
  };
  const tick = () => {
    const now = performance.now();
    if (now - started >= 120000 || now - progressed >= 30000) {
      const reason = now - started >= 120000 ? '超过 120 秒总时限' : '30 秒无进展';
      const bytes = (loaded / 1048576).toFixed(2) + (total > 0 ? ' / ' + (total / 1048576).toFixed(2) : '') + ' MiB';
      // Preserve the diagnostic error when abort synchronously triggers onabort/onloadend.
      finish(false, new Error(phase + '：' + reason + '（' + bytes + '）'));
      try { task?.abort(); } catch (_) { }
      return;
    }
    timer = setTimeout(tick, 1000);
  };
  timer = setTimeout(tick, 1000);
  try {
    task = GM.download({ ...options, onprogress(event) {
      if (settled) return;
      if (Number.isFinite(event.loaded) && event.loaded > loaded) {
        loaded = event.loaded; progressed = performance.now();
      }
      if (Number.isFinite(event.total) && event.total > 0) total = event.total;
      phase = total > 0 && loaded >= total ? '等待文件发布及完成回调' : '下载及响应回传';
    } });
    Promise.resolve(task).then(value => {
      if (settled) return;
      phase = '验证返回的 Blob'; progressed = performance.now();
      return verify(value);
    }).then(value => finish(true, value), error => finish(false, error));
  } catch (error) { finish(false, error); }
})
;
  await check('download_capacity', () => {
    let loaded = 0, ended = 0;
    return downloadWithProgress({ url: root + 'large-download', name: downloadPrefix + '-capacity.bin', anonymous: true,
      onload() { loaded++; }, onloadend() { ended++; } }, async result => {
      assert(loaded === 1 && ended === 1, '大文件完成回调未恰好执行一次');
      assert(result.loaded === 33 * 1024 * 1024 + 1 && result.url.startsWith('content://'), '大文件未完整保存');
      assert(result.response instanceof Blob && result.response.size === result.loaded, '大下载未返回完整 Blob');
      const tail = new Uint8Array(await result.response.slice(-3).arrayBuffer());
      for (let i = 0; i < tail.length; i++) assert(tail[i] === (((result.loaded - 3 + i) * 31 + 7) & 255), '下载 Blob 尾部不完整');
    });
  }, 125000);
  await check('download_blob', async () => {
    const file = new File(['file sample'], downloadPrefix + '-file.txt', { type: 'text/plain' });
    const saved = await GM.download({ url: file, name: file.name });
    assert(saved.response instanceof Blob && await saved.response.text() === 'file sample', 'File 保存或响应错误');
    for (const policy of ['default', 'uniquify']) {
      const name = downloadPrefix + '-' + policy + '.bin';
      const first = await GM.download('data:application/octet-stream;base64,QQ==', name);
      const second = await GM.download({ name, url: new Blob(['B']),
        ...(policy === 'default' ? {} : { conflictAction: policy }) });
      assert(first.url !== second.url, '重名下载覆盖原文件');
      for (const conflictAction of ['overwrite', 'prompt']) {
        let error;
        try { GM.download({ name, url: new Blob(['C']), conflictAction }); } catch (e) { error = e; }
        assert(error instanceof Error && error.message.includes(conflictAction), '未明确拒绝冲突策略');
      }
    }
    const bytes = new Uint8Array(300 * 1024);
    for (let i = 0; i < bytes.length; i++) bytes[i] = (i * 31 + 7) & 255;
    let ended = 0, progress = 0;
    const result = await GM.download({ url: new Blob([bytes]), name: downloadPrefix + '-direct.bin',
      onprogress(event) { progress = event.loaded; }, onloadend() { ended++; } });
    assert(result.loaded === bytes.length && progress === bytes.length && ended === 1, 'Blob 分块大小、进度或结束回调错误');
    assert(result.response instanceof Blob && result.response.size === bytes.length, '本地下载未返回 Blob');
    const objectUrl = URL.createObjectURL(new Blob(['网页 Blob 下载 😀'], { type: 'text/plain' }));
    try {
      await new Promise((resolve, reject) => {
        const handle = GM_download({ url: objectUrl, name: downloadPrefix + '-object.txt',
          onload: resolve, onerror: reject });
        assert(handle && typeof handle.abort === 'function', '传统下载没有返回取消句柄');
      });
    } finally { URL.revokeObjectURL(objectUrl); }
  }, 30000);
  await check('download_data', async () => {
    const result = await GM.download({ url: 'data:text/plain;charset=utf-8,' + encodeURIComponent('data 下载 中文 😀'),
      name: downloadPrefix + '-data.txt' });
    assert(result.loaded === new TextEncoder().encode('data 下载 中文 😀').length, 'data 下载字节数错误');
    assert(await result.response.text() === 'data 下载 中文 😀', 'data 下载响应内容错误');
  }, 30000);
  await check('download_http', async () => {
    for (const cookiePartition of [{}, { topLevelSite: 'https://example.test' }]) {
      const options = { url: root + 'rejected-option', name: downloadPrefix + '-http.json', anonymous: true, cookiePartition };
      let callbacks = 0;
      const handle = GM_download({ ...options, onerror(e) { if (e.message.includes('cookiePartition')) callbacks++; } });
      assert(handle === undefined && callbacks === 1, '传统下载没有在初始化时拒绝分区选项');
      let reason;
      try { GM.download(options); } catch (e) { reason = e; }
      assert(reason instanceof Error && reason.message.includes('cookiePartition'), '现代下载没有拒绝分区选项');
    }
    const result = await GM.download({ url: root + 'json', cookiePartition: null, name: downloadPrefix + '-http.json', anonymous: true });
    assert(result.status === 200 && result.url.startsWith('content://'), 'HTTP 下载没有发布文件');
    assert(result.readyState === 4 && result.response instanceof Blob && JSON.parse(await result.response.text()).ok,
      'HTTP 下载未返回响应 Blob');
  }, 30000);
  await check('download_abort', async () => {
    let aborted = 0, ended = 0;
    const task = GM.download({ url: root + 'slow', name: downloadPrefix + '-abort.bin', anonymous: true,
      onabort() { aborted++; }, onloadend() { ended++; } });
    let settled = false;
    task.then(() => { settled = true; }, () => { settled = true; });
    await new Promise(resolve => setTimeout(resolve, 700));
    task.abort();
    await Promise.resolve();
    assert(!settled && aborted === 1 && ended === 1, '下载取消没有正确交付结束回调');
    task.abort(); assert(aborted === 1 && ended === 1, '重复取消再次调用了回调');
  });
  document.documentElement.dataset.complete = 'yes';
})();
