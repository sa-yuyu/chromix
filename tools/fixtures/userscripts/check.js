  let step = 0;
  const assert = (ok, message) => { step++; if (!ok) throw new Error(message); };
  const check = async (id, fn) => {
    step = 0;
    let ok = false;
    try { await fn(); ok = true; } catch (_) {}
    const data = document.documentElement.dataset;
    const rows = JSON.parse(data.reports || '[]');
    rows.push({id, ok, step, realm:GM_info.injectInto});
    data.reports = JSON.stringify(rows);
  };
