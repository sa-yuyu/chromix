// @noframes
// @inject-into content
// @run-at document-end
// @grant GM.cookie
// @connect 127.0.0.1
// ==/UserScript==
(async () => {
  const profile = location.pathname.endsWith('/profile');
  const name = 'cx_'+location.pathname.split('/')[1];
  const path = location.pathname;
  const data = {name,path,secure:false,expirationDate:Date.now()/1000+45,value:'fixture'};
  const result = {};
  const denied = async operation => {
    try { await operation(); return false; } catch (_) { return true; }
  };
  try {
    await GM.cookie.set(data);
    const current = profile ? {storeId:'0'} : {};
    const has = async () => (await GM.cookie.list({name,path,...current})).some(
      c => c.value === 'fixture' && (!profile || c.storeId === '0'));
    result.control = await has();
    const outside = profile ? {storeId:'1'} : {url:new URL('outside',location.href).href};
    result.read = await denied(() => GM.cookie.list({...outside,name,path}));
    result.write = await denied(() => GM.cookie.set({...data,...outside,value:'denied'}));
    result.remove = await denied(() => GM.cookie.delete({...outside,name}));
    result.unchanged = await has();
  } finally {
    try { await GM.cookie.delete({name}); } finally { document.cookie = name+'=; Max-Age=0; Path='+path; }
  }
  result.cleaned = (await GM.cookie.list({name,path})).length === 0;
  await fetch(new URL('result',location.href), {method:'POST',body:JSON.stringify(result)});
})();
