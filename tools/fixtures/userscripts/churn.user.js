// @run-at document-end
// @inject-into content
// @grant GM.setValue
// @grant GM.getValue
// @noframes
// ==/UserScript==
(async () => {
__CHECK__
  const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
  const root = new URL('./', location.href).href;
    await check('iframe_churn', async () => {
      const base = root.replace('127.0.0.1', 'localhost');
      const created = [];
      for (let i = 0; i < 8; i++) {
        const frame = document.createElement('iframe');
        frame.src = base + 'frame?case=churn&i=' + i;
        document.body.appendChild(frame);
        created.push(frame);
        await wait(20);
        if (created.length > 2) created.shift().remove();
      }
      await wait(60);
      while (created.length) created.shift().remove();
      await wait(80);
      const probe = 'churn_' + Date.now();
      await GM.setValue('__churnProbe', probe);
      assert(await GM.getValue('__churnProbe') === probe, '短命跨源 iframe 压测后主连接通信中断');
    }, 15000);
  document.documentElement.dataset.complete = 'yes';
})();
