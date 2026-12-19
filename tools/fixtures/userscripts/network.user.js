// @noframes
// @inject-into content
// @run-at document-end
// @grant GM.xmlHttpRequest
// @grant GM.xmlhttpRequest
// @grant GM_xmlhttpRequest
// @connect localhost
// @connect 127.0.0.1
// ==/UserScript==
(async () => {
__CHECK__
  const root = new URL('./', location.href).href;
  await check('xhr_json', async () => {
    const local = await GM.xmlHttpRequest({url:'data:application/json,%7B%22n%22%3A42%7D', responseType:'json'});
    assert(local.status === 200 && local.response.n === 42, '本地 JSON 响应解码失败');
    const bytes = await GM.xmlHttpRequest({url:'data:application/octet-stream;base64,AP8=', responseType:'arraybuffer'});
    assert(new Uint8Array(bytes.response).join() === '0,255', '本地二进制响应错误');
    const invalid = await GM.xmlHttpRequest({url:'data:;base64,!'}).then(() => null, e => e);
    assert(invalid?.status === 0, '非法 data URL 未拒绝');
    const response = await GM.xmlHttpRequest({ url: root.replace('127.0.0.1', 'localhost') + 'json', responseType: 'json', anonymous: true });
    assert(response.status === 200 && response.response.ok === true, '跨主机 JSON 请求失败');
  });
  await check('xhr_capacity', async () => {
    const text = '容量😀'.repeat(70000);
    const echoed = await GM.xmlHttpRequest({ method: 'POST', url: root + 'echo-large', data: text, anonymous: true });
    assert(echoed.responseText === text && echoed.response === text, '大正文或 UTF-8 分块响应错误');
    const block = new Uint8Array(1024 * 1024).fill(0xa5);
    const upload = new Blob(Array(16).fill(block));
    const accepted = await GM.xmlHttpRequest({ method: 'POST', url: root + 'upload-limit',
      data: upload, anonymous: true, timeout: 30000 });
    assert(accepted.status === 200 && accepted.responseText === 'ok', '16 MiB 二进制上传不完整');
    const source = new Uint8Array(700003).fill(65);
    const replay = GM.xmlHttpRequest({url:root+'upload-redirect', method:'POST',
      data:source, anonymous:true, timeout:10000});
    source.fill(66);
    assert((await replay).responseText === 'replayed', '307 重发的分块正文不一致');
    const binary = await GM.xmlHttpRequest({ url: root + 'large-binary', responseType: 'arraybuffer', anonymous: true });
    const bytes = new Uint8Array(binary.response);
    assert(bytes.length === 1024 * 1024 + 3, '大二进制响应长度错误');
    for (let i = 0; i < bytes.length; i++) assert(bytes[i] === ((i * 31 + 7) & 255), '大二进制内容错误');
  }, 60000);
  await check('xhr_post', async () => {
    const response = await GM.xmlHttpRequest({ method: 'PATCH', url: root + 'echo', data: '正文 中文 😀', anonymous: true });
    assert(response.status === 200 && response.responseText === '正文 中文 😀', 'PATCH 正文回传错误');
    const form = new FormData(); form.append('field', 'first'); form.append('field', 'second');
    for (const data of ['', form, new Uint8Array([0, 7, 128, 255])]) {
      const up = [], down = [];
      let uploadEnds = 0, ends = 0;
      const reply = await GM.xmlHttpRequest({ url: root + 'echo', method: 'POST', anonymous: true,
        data, responseType: 'blob', upload: { onprogress(e) { up.push(e.loaded); }, onloadend() { uploadEnds++; } },
        onprogress(e) { down.push(e.loaded); }, onloadend() { ends++; } });
      assert(reply.response instanceof Blob && ends === 1, 'Blob 类型或结束次数错误');
      const size = reply.response.size;
      if (data === form) {
        const text = await reply.response.text();
        assert(text.includes('first') && text.indexOf('second') > text.indexOf('first'), '表单重复字段丢失');
      } else if (data === '') assert(size === 0, '空正文错误');
      else assert(new Uint8Array(await reply.response.arrayBuffer()).join() === data.join(), '二进制正文错误');
      for (const progress of [up, down]) {
        assert(progress.every((n, i) => n >= (progress[i - 1] || 0)) && (progress.at(-1) ?? 0) === size,
          '进度倒退或最终字节数错误');
      }
      assert(uploadEnds === (up.length ? 1 : 0), '上传结束次数错误');
    }
  });
  await check('xhr_legacy', () => new Promise((resolve, reject) => {
    GM_xmlhttpRequest({ url: root + 'json', anonymous: true, onload(response) {
      try { assert(response.status === 200 && JSON.parse(response.responseText).ok, '传统回调结果错误'); resolve(); }
      catch (error) { reject(error); }
    }, onerror: reject, ontimeout: reject });
  }));
  await check('xhr_options', async () => {
    let error, loaded = false;
    const invalid = GM_xmlhttpRequest({ onerror(value) { error = value; } });
    assert(invalid === undefined && error instanceof Error, '初始化错误未交给 onerror');
    const cleared = new FormData();
    cleared.append('field', 'value');
    cleared.delete('field');
    for (const options of [{url:''}, {method:'bad method'}, {headers:{'bad name':'x'}},
      {method:'POST', data:new FormData()}, {method:'POST', data:cleared}]) {
      const order = [];
      const task = GM.xmlHttpRequest({url:root+'rejected-option', anonymous:true, ...options,
        onerror(e) { error = e; order.push(e.name); }, onloadend() { order.push('end'); }});
      order.push(typeof task.then);
      await task.catch(e => order.push(e === error ? 'same' : 'different'));
      assert(order.join() === 'function,Error,same', '打开请求失败时的错误类型或回调顺序错误');
    }
    for (const [redirect, timeout, fetch] of [['manual',-1,false], ['error',3200.5,true], ['unknown',2147483648,false]]) {
      const reply = await GM.xmlHttpRequest({url:root+'redirect', anonymous:true, cookiePartition:{},
        cookie:'', synchronous:true, responseType:'stream', redirect, fetch, timeout, nocache:true, revalidate:true});
      assert(reply.status === 200 && reply.finalUrl === root+'request-info' && typeof reply.response === 'string',
        '扩展选项影响了重定向或默认响应类型');
      const headers = JSON.parse(reply.response).headers;
      assert(!('cache-control' in headers) && !('pragma' in headers), '额外发送了缓存控制头');
    }
    for (const [data, binary, expected] of [[{},false,'[object Object]'],['é',true,'é'],[new Uint8Array([65,66]),true,'65,66']]) {
      const reply = await GM.xmlHttpRequest({url:root+'echo', method:'POST', anonymous:true, data, binary, responseType:'arraybuffer'});
      assert(new Uint8Array(reply.response).join() === new TextEncoder().encode(expected).join(), '正文转换或编码错误');
    }
    const options = { url: root + 'json', cookiePartition: null, responseType: 'json', anonymous: true, onload() { loaded = true; } };
    const pending = GM.xmlHttpRequest(options);
    options.onload = () => { loaded = false; }; options.responseType = 'text';
    const response = await pending;
    assert(loaded && response.response.ok, '调用后修改参数影响了正在执行的请求');
    assert(Object.getOwnPropertyDescriptor(response, 'response').writable, '响应读取后未转为普通属性');
    response.response = 'changed'; assert(response.response === 'changed', '响应属性不可修改');
  });
  await check('xhr_document', async () => {
    const xml = await GM.xmlHttpRequest({ url: root + 'xml', anonymous: true });
    assert(typeof xml.response === 'string' && xml.response === xml.responseText, '默认响应文本错误');
    assert(xml.responseXML instanceof Document && xml.responseXML.contentType === 'application/xml', '默认 XML 响应未解析');
    assert(xml.responseXML.querySelector('value').textContent === '中文' && xml.responseXML === xml.responseXML, 'XML 内容或缓存错误');
    const html = await GM.xmlHttpRequest({ url: root + 'xml', responseType: 'document', anonymous: true });
    assert(html.response instanceof Document && html.response === html.responseXML && html.response.contentType === 'text/html', 'document 响应与暴力猴不一致');
    const invalid = await GM.xmlHttpRequest({ url: root + 'invalid-json', responseType: 'json', anonymous: true });
    assert(invalid.status === 200 && invalid.response === null, '无效 JSON 不应变成网络失败');
  });
  await check('xhr_identity', async () => {
    const response = await GM.xmlHttpRequest({ url: root + 'request-info', responseType: 'json', anonymous: true });
    assert(response.response.headers['user-agent'] === navigator.userAgent, '默认 UA 与浏览器不一致');
    if (navigator.userAgentData) {
      assert(response.response.headers['sec-ch-ua-mobile'] === (navigator.userAgentData.mobile ? '?1' : '?0'), '移动端标识不一致');
      assert(response.response.headers['sec-ch-ua-platform'] === JSON.stringify(navigator.userAgentData.platform), '平台标识不一致');
    }
    const custom = await GM.xmlHttpRequest({ url: root + 'request-info', method: 'PROPFIND',
      headers: { 'uSeR-aGeNt': 'Userscript-custom-UA' }, data: '自定义方法', responseType: 'json', anonymous: true });
    assert(custom.response.method === 'PROPFIND' && custom.response.body === '自定义方法', '自定义方法或正文错误');
    assert(custom.response.headers['user-agent'] === 'Userscript-custom-UA', '自定义 UA 被默认值覆盖');
  });
  await check('xhr_stream_body', async () => {
    const bytes = new TextEncoder().encode('流正文 中文 😀');
    const body = new ReadableStream({ start(controller) {
      controller.enqueue(bytes.slice(0, 5)); controller.enqueue(bytes.slice(5)); controller.close();
    } });
    const response = await GM.xmlHttpRequest({ url: root + 'echo', method: 'POST', data: body, anonymous: true });
    assert(response.responseText === '流正文 中文 😀' && !body.locked, '流正文或锁释放错误');
    let cancelled = false;
    const pendingBody = new ReadableStream({ cancel() { cancelled = true; } });
    const task = GM.xmlHttpRequest({ url: root + 'echo', method: 'POST', data: pendingBody, anonymous: true });
    let settled = false;
    task.then(() => { settled = true; }, () => { settled = true; });
    await new Promise(resolve => setTimeout(resolve, 20));
    task.abort();
    await new Promise(resolve => setTimeout(resolve, 20));
    assert(!settled && cancelled && !pendingBody.locked, '取消请求没有释放正文流');
    cancelled = false;
    const stalled = new ReadableStream({ cancel() { cancelled = true; } });
    const events = [];
    let end;
    const finished = new Promise(resolve => { end = resolve; });
    const request = GM.xmlHttpRequest({ url: root + 'rejected-upload', method: 'POST', data: stalled,
      anonymous: true, timeout: 250, ontimeout() { events.push('timeout'); }, onloadend() { events.push('end'); end(); } });
    const guard = setTimeout(() => request.abort(), 2000);
    request.then(() => events.push('resolved'), () => events.push('rejected'));
    try { await finished; await Promise.resolve(); } finally { clearTimeout(guard); }
    assert(events.join() === 'timeout,end' && cancelled && !stalled.locked, '流准备超时未终止请求');
    cancelled = false;
    const overflow = new ReadableStream({
      start(controller) {
        controller.enqueue(new Uint8Array(16 * 1024 * 1024));
        controller.enqueue(new Uint8Array(1));
      },
      cancel() { cancelled = true; }
    });
    const tooLarge = GM.xmlHttpRequest({ url: root + 'rejected-upload', method: 'POST', data: overflow, anonymous: true });
    const stop = setTimeout(() => tooLarge.abort(), 3000);
    try {
      const error = await tooLarge.then(() => null, e => e.error);
      assert(error?.includes('16 MiB') && cancelled && !overflow.locked, '上传流超限未及时取消');
    } finally { clearTimeout(stop); }
  });
  await check('xhr_error', async () => {
    const cached = await GM.xmlHttpRequest({ url: root + 'unchanged', anonymous: true,
      headers: { 'If-None-Match': '"rev1"' }, timeout: 2000 });
    assert(cached.status === 304 && !cached.loaded && cached.responseText === '', '304 不应读取缓存正文');
    const response = await GM.xmlHttpRequest({ url: root + 'missing', anonymous: true });
    assert(response.status === 404, 'HTTP 404 应通过 onload/resolve 返回');
  });
  await check('xhr_abort', async () => {
    const events = [];
    const request = GM.xmlHttpRequest({ url: root + 'slow', anonymous: true,
      onabort() { events.push('abort'); }, onloadend() { events.push('end'); } });
    request.then(() => events.push('resolved'), () => events.push('rejected'));
    await new Promise(resolve => setTimeout(resolve, 700));
    request.abort();
    await Promise.resolve();
    assert(events.join() === 'abort,end', '取消请求回调或 Promise 状态错误');
  });
  document.documentElement.dataset.complete = 'yes';
})();
