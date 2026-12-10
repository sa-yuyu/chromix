// Real GM calls, checked independently by the isolated native diagnostic engine.
async ({ check, report, rows, assert, wait, bounded, status, phase, system, root }) => {
  // Each phase runs once. Keep replies unique even across a fresh document's GM storage snapshot.
  let sequence = phase === 'main' ? 0 : phase === 'leave' ? 100 : 200;
  const probe = async op => {
    const current = ++sequence;
    await GM.setValue('__browserProbe', { sequence: current, op });
    for (const deadline = Date.now() + 5500; Date.now() < deadline;) {
      const reply = await GM.getValue('__browserReply');
      if (reply?.sequence === current) { assert(reply.ok, reply.detail); return; }
      await wait(100);
    }
    throw new Error('原生状态未符合预期：' + op);
  };
  const until = async test => { for (const deadline = Date.now() + 5500; Date.now() < deadline && !test();) await wait(100); assert(test(), '未收到完成回调'); };
  if (phase === 'restore') {
    if (system && !rows.notification_leave) await check('notification_leave', () => probe('notice:after-reload'));
    return;
  }
  if (phase === 'leave') {
    if (system) {
      const start = performance.now();
      try {
        GM.notification({ text: 'Chrome Userscripts leave', silent: true, timeout: 60000 });
        await probe('notice:leave');
      } catch (error) {
        await report('notification_leave', false, error.message || String(error), false, Math.round(performance.now() - start));
      }
    }
    return;
  }
  await check('tabs_lifecycle', async () => {
    let first, second, closed = 0;
    try {
      first = GM.openInTab(root + 'tab', { active: false });
      assert(first && typeof first.close === 'function' && !first.closed, '现代标签页句柄错误');
      first.onclose = () => { closed++; };
      await probe('tab:first'); first.close(); first.close();
      await until(() => first.closed && closed === 1); await probe('tab:first-closed');
      second = GM_openInTab(root + 'tab', true);
      second.onclose = () => { closed++; };
      await probe('tab:second'); await probe('tab:external-close');
      await until(() => second.closed && closed === 2); second.close();
      await probe('tab:all-closed'); await wait(250);
      assert(closed === 2, '关闭回调重复');
    } finally { first?.close(); second?.close(); }
  }, 30000);
  await check('gm_log', async () => {
    assert(GM_log('selftest-plain') === undefined, '传统日志返回值错误');
    assert(GM.log({ selftest: '中文😀' }) === undefined, '现代日志返回值错误');
    GM_log('selftest-large ' + 'x'.repeat(10000));
    await probe('log'); await wait(500); await probe('log');
  }, 15000);
  if (!system) return;
  await check('clipboard', async () => {
    await probe('clipboard:begin');
    try {
      let callbacks = 0;
      await bounded(new Promise(resolve => GM_setClipboard('Chrome Userscripts clipboard 中文 😀', 'text', () => { callbacks++; resolve(); })));
      await probe('clipboard:text');
      await bounded(new Promise(resolve => GM.setClipboard('<b>Chrome Userscripts clipboard 中文 😀</b>', { type: 'html' }, () => { callbacks++; resolve(); })));
      await probe('clipboard:html'); assert(callbacks === 2, '剪贴板回调次数错误');
    } finally { await probe('clipboard:restore'); }
  }, 25000);
  await check('notifications', async () => {
    let first, second, timeout, oldDone = 0, newDone = 0, expired = 0;
    try {
      first = GM_notification({ text: 'Chrome Userscripts first', tag: 'selftest', silent: true, ondone() { oldDone++; } });
      await probe('notice:first');
      second = GM.notification({ text: 'Chrome Userscripts second', tag: 'selftest', silent: true, ondone() { newDone++; } });
      await probe('notice:second'); await until(() => oldDone === 1);
      await first.remove(); await probe('notice:second');
      await second.remove(); await second.remove(); await until(() => newDone === 1); await probe('notice:empty');
      timeout = GM.notification({ text: 'Chrome Userscripts timeout', silent: true, timeout: 3000, ondone() { expired++; } });
      await probe('notice:timeout'); await until(() => expired === 1); await probe('notice:empty');
      assert(oldDone === 1 && newDone === 1 && expired === 1, '通知完成回调重复');
    } finally { await first?.remove(); await second?.remove(); await timeout?.remove(); }
  }, 35000);
  await check('notification_click', async () => {
    let clicked = 0, done = 0;
    const notice = GM.notification({ title: '用户脚本自动测试：请点此通知', text: 'Chrome Userscripts click', silent: true, timeout: 90000,
      onclick(event) { event.preventDefault(); clicked++; }, ondone() { done++; } });
    try {
      await probe('notice:click');
      status.textContent = '请下拉通知栏，点击“用户脚本自动测试：请点此通知”，然后回到本页（90 秒内）。';
      for (const deadline = Date.now() + 90000; Date.now() < deadline && !done;) await wait(100);
      assert(clicked === 1 && done === 1, '未点击通知，或点击/结束回调次数错误'); await probe('notice:empty');
    } finally { await notice.remove(); }
  }, 110000);
}
