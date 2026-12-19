// @run-at document-end
// @grant GM.xmlHttpRequest
// ==/UserScript==
(async () => {
  const mode = location.pathname.split('/').pop();
  const root = new URL('./', location.href).href;
  let passed = 0;
  async function transfer(n) {
    const bytes = new Uint8Array(700003).fill(n);
    const result = await GM.xmlHttpRequest({
      url: root + 'echo', method: 'POST', data: bytes,
      anonymous: true, timeout: 12000, responseType: 'arraybuffer',
    });
    const reply = new Uint8Array(result.response);
    if (reply.length !== bytes.length || !reply.every(v => v === n)) throw new Error('bytes');
    passed++;
  }
  try {
    await transfer(11);
    if (mode !== 'fallback') await Promise.all([transfer(12), transfer(13), transfer(14)]);
  } finally {
    document.documentElement.dataset.transfers = String(passed);
  }
})();
