const data = document.documentElement.dataset;
data.siteRan = 'yes';
data.earlySeen = String(window.__selftestEarly === 42);
window.__selftestPage = 41;
for (const realm of ['page', 'content', 'auto']) {
  data[realm + 'Seen'] = String(window['__selftestCsp_' + realm] === 42);
}
window.addEventListener('load', async () => {
  const page = location.pathname.split('/').pop();
  if (page === 'tabs') {
    const timer = setInterval(async () => {
      if (data.complete) { clearInterval(timer); return; }
      if ((await (await fetch('observed')).text()) === 'modern') {
        clearInterval(timer);
        data.observed = 'modern';
      }
    }, 120);
  }
  const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
  if (['normal', 'strict'].includes(page)) {
    await pause(3500);
  } else {
    const deadline = performance.now() + 90000;
    while (!data.complete && performance.now() < deadline) await pause(50);
    await pause(200);
  }
  const records = JSON.parse(data.reports || '[]');
  const response = await fetch('report', {method:'POST', body:JSON.stringify({
    records, page, missed:data.complete === 'miss', visible: !document.hidden, origin:performance.timeOrigin,
    csp: data.inlineRan !== 'yes', site: data.siteRan === 'yes'
  })});
  if (response.ok && page === 'navigation') location.assign('revisit');
  if (response.ok && page === 'capacity') location.assign('restore');
}, {once:true});
