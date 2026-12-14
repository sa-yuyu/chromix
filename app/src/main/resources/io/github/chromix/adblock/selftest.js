// SPDX-License-Identifier: GPL-3.0-or-later
(async () => {
  const root = new URL('./', location.href).href;
  const output = window.__adblockSelfTest = { root, results: {}, done: false };
  const status = document.querySelector('#status');
  const delay = ms => new Promise(resolve => setTimeout(resolve, ms));
  const check = (value, message) => { if (!value) throw new Error(message); };
  const params = new URL(location.href).searchParams;
  const groupsParam = (params.get('groups') || 'all').split(',').filter(Boolean);
  const runAll = groupsParam.includes('all');
  const hasGroup = g => runAll || groupsParam.includes(g);
  const wantFilter = hasGroup('web_filter');
  const wantScriptlet = hasGroup('scriptlet_oopif');
  const run = async (id, fn) => {
    const started = performance.now();
    try {
      await fn();
      output.results[id] = { ok: true, message: '通过', durationMs: Math.round(performance.now() - started) };
    } catch (error) {
      output.results[id] = { ok: false, message: String(error.message || error), durationMs: Math.round(performance.now() - started) };
    }
  };
  const fetchText = async path => {
    const response = await fetch(path, { cache: 'no-store', signal: AbortSignal.timeout(6000) });
    check(response.ok, 'HTTP ' + response.status);
    return response.text();
  };
  const hidden = selector => getComputedStyle(document.querySelector(selector)).display === 'none';
  const wait = async predicate => {
    const deadline = Date.now() + 12000;
    while (!predicate()) { check(Date.now() < deadline, '元素隐藏未在时限内生效'); await delay(100); }
  };
  try {
    const deadline = Date.now() + 30000;
    for (;;) {
      if ((await (await fetch('state', { cache: 'no-store' })).json()).ready) break;
      check(Date.now() < deadline, '过滤连接等待超时');
      await delay(200);
    }
    // The first load establishes the native connection. Only a new document can test early registration.
    if (params.get('armed') !== '1') {
      const next = new URL(root + 'page');
      next.searchParams.set('armed', '1');
      if (params.get('groups')) next.searchParams.set('groups', params.get('groups'));
      location.replace(next.href);
      return;
    }
    status.textContent = '正在检查实际请求与页面元素…';
    if (wantScriptlet) {
    await run('web_scriptlet_early', () => {
      check(window.__adblockFirst?.early === true, '常量脚本未在站点首个脚本前执行');
      check(window.__adblockFirst?.excepted === true, '别名对应的例外规则未生效');
    });
    await run('web_scriptlet_frames', async () => {
      const paths = {
        same: root + 'scriptlet-frame?case=same',
        cross: root.replace('://127.0.0.1:', '://localhost:') + 'scriptlet-frame?case=cross',
        nested: root + 'scriptlet-frame?case=nested',
      };
      const reports = new Map(), frames = [];
      const listener = event => {
        const data = event.data, expected = paths[data?.adblockFrame];
        if (!expected || data.url !== expected || event.origin !== new URL(expected).origin) return;
        // The URL alone is insufficient; bind each result to its live frame window.
        if (data.adblockFrame === 'same' && event.source !== frames[0]?.contentWindow) return;
        if (data.adblockFrame === 'cross' && event.source !== frames[1]?.contentWindow) return;
        if (data.adblockFrame === 'nested' && event.source !== frames[1]?.contentWindow?.frames[0]) return;
        reports.set(data.adblockFrame, data);
      };
      addEventListener('message', listener);
      try {
        for (const kind of ['same','cross']) {
          const frame = document.createElement('iframe'); frames.push(frame);
          frame.src = paths[kind]; document.body.append(frame);
        }
        const deadline = Date.now() + 12000;
        while (reports.size < 3) { check(Date.now() < deadline, '未收到框架结果：' + Object.keys(paths).filter(k => !reports.has(k)).join(', ')); await delay(100); }
        if (groupsParam.includes('trial')) {
          const summarize = r => ({early:r.early, excepted:r.excepted, first:r.runs || 0, load:r.finalRuns || 0});
          const trial = output.frameTrial = {retries:[]};
          for (const [kind, report] of reports) trial[kind] = summarize(report);
          removeEventListener('message', listener);
          frames.forEach(frame => frame.remove());
          // Recreate the outer frame without its nested child and never delay the first inline script.
          for (let i = 0; i < 3; ++i) {
            const frame = document.createElement('iframe');
            frame.src = paths.cross.replace('case=cross', 'case=retry' + i);
            const result = await new Promise(resolve => {
              const finish = value => {
                clearTimeout(timer); removeEventListener('message', receive); frame.remove(); resolve(value);
              };
              const receive = e => {
                if (e.source === frame.contentWindow && e.origin === new URL(frame.src).origin && e.data?.url === frame.src)
                  finish(summarize(e.data));
              };
              const timer = setTimeout(() => finish({timeout:true}), 2500);
              addEventListener('message', receive);
              document.body.append(frame);
            });
            trial.retries.push(result);
          }
        }
        let worker, timer;
        try {
          worker = new Worker(root + 'scriptlet-worker.js');
          const started = performance.now();
          const reply = await new Promise((resolve, reject) => {
            timer = setTimeout(() => reject(new Error('Worker 响应超时 / Worker response timed out')), 2000);
            worker.onmessage = event => resolve(event.data);
            worker.onerror = () => reject(new Error('Worker 加载或执行失败 / Worker load or execution failed'));
          });
          check(reply === 42, 'Worker 回包错误 / Unexpected Worker response');
          if (output.frameTrial) output.frameTrial.workerReplyMs = Math.round(performance.now() - started);
        } finally { clearTimeout(timer); worker?.terminate(); }
        const missing = [], leaked = [];
        for (const [kind, report] of reports) {
          if (!report.early) missing.push(kind);
          if (!report.excepted) leaked.push(kind);
          if (report.early) check(report.runs === 1 && report.finalRuns === 1,
            kind + ' 执行次数不符 / Expected exactly one Scriptlet run');
        }
        check(!missing.length && !leaked.length, [
          missing.length && '首段脚本前未生效 / Not active before first script: ' + missing.join(', '),
          leaked.length && '例外规则未生效 / Exception ignored: ' + leaked.join(', '),
        ].filter(Boolean).join('; '));
        if (output.frameTrial) check(output.frameTrial.retries.every(r => r.early && r.excepted && r.first === 1 && r.load === 1),
          '重建框架检查失败 / Recreated frame failed');
      } finally { removeEventListener('message', listener); frames.forEach(frame => frame.remove()); }
    });
    }
    if (wantFilter) {
    let filterReports;
    await run('web_frame_network', async () => {
      const paths = {same: root+'filter-frame?case=same', cross: root.replace('://127.0.0.1:', '://localhost:')+'filter-frame?case=cross', nested: root+'filter-frame?case=nested'};
      const reports = new Map(), frames = [];
      const listener = event => {
        const data=event.data, kind=data?.adblockFilterFrame, expected=paths[kind];
        if (!expected || data.url!==expected || event.origin!==new URL(expected).origin) return;
        const source=kind==='same'?frames[0]?.contentWindow:kind==='cross'?frames[1]?.contentWindow:frames[1]?.contentWindow?.frames[0];
        if(event.source===source) reports.set(kind,data);
      };
      addEventListener('message',listener);
      try {
        for(const kind of ['same','cross']){const f=document.createElement('iframe');frames.push(f);f.src=paths[kind];document.body.append(f);}
        const deadline=Date.now()+25000;
        while(reports.size<3){check(Date.now()<deadline,'未收到过滤框架结果：'+Object.keys(paths).filter(k=>!reports.has(k)).join(', '));await delay(100);}
        filterReports=reports;
        for(const [kind,r]of reports)check(r.network,kind+' 网络过滤失败：'+r.networkError);
      } finally {removeEventListener('message',listener);frames.forEach(f=>f.remove());}
    });
    await run('web_frame_cosmetic',()=>{
      check(filterReports?.size===3,'未收到完整的框架元素隐藏结果');
      for(const [kind,r]of filterReports)check(r.cosmetics,kind+' 元素隐藏失败：'+r.cosmeticsError);
    });
    await run('web_allow', async () => {
      check(await fetchText(root + 'allowed') === 'fixture-ok', '正常请求未成功返回');
      check(await fetchText('exception') === 'fixture-ok', '例外规则未放行');
    });
    await run('web_block', async () => {
      let blocked = false;
      try { await fetchText('blocked-v2'); } catch (error) {
        // Timeout is not proof of a blocked request.
        blocked = error instanceof TypeError;
      }
      check(blocked, '应拦截的请求未被取消');
      check(await fetchText('blocked-v1') === 'fixture-ok', '已移除的旧规则仍在拦截');
    });
    await run('web_rewrite', async () => {
      check(await fetchText('rewrite?track=1&keep=2') === 'keep=2', '跟踪参数未正确移除');
    });
    await run('web_worker_query', async () => {
      const worker = new Worker('query-worker.js');
      let timeout;
      try {
        const query = await new Promise((resolve, reject) => {
          timeout = setTimeout(() => reject(new Error('Worker 请求超时')), 6000);
          worker.onmessage = event => resolve(event.data);
          worker.onerror = () => reject(new Error('Worker 脚本加载失败'));
          worker.postMessage('start');
        });
        check(query === 'keep=worker', '服务器收到的 Worker 查询参数为 ' + query);
      } finally {
        clearTimeout(timeout);
        worker.terminate();
      }
    });
    await run('web_cosmetic', async () => {
      await wait(() => hidden('.ab-static'));
      check(!hidden('.ab-keep'), '正常内容被错误隐藏');
      const dynamic = document.createElement('div');
      dynamic.className = 'ab-dynamic'; dynamic.textContent = '动态测试元素';
      document.body.append(dynamic);
      await wait(() => hidden('.ab-dynamic'));
    });
    }
    if (wantScriptlet) {
    await run('web_oopif_churn', async () => {
      const base = root.replace('://127.0.0.1:', '://localhost:');
      const created = [];
      for (let i = 0; i < 8; i++) {
        const frame = document.createElement('iframe');
        frame.src = base + 'churn-frame?i=' + i;
        document.body.append(frame);
        created.push(frame);
        await delay(20);
        if (created.length > 2) created.shift().remove();
      }
      await delay(60);
      while (created.length) created.shift().remove();
      await delay(100);
      check(await fetchText('rewrite?track=1&keep=2') === 'keep=2', '短命跨源 iframe 压测后过滤连接中断');
    });
    }
  } catch (error) { output.fatal = String(error.message || error); }
  output.done = true;
  status.textContent = '网页检查结束。请返回模块设置 → 自动测试 → 广告拦截，查看或复制完整报告。';
})();
