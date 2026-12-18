// Runs at body creation, while the fixture's external script holds DOMContentLoaded.
const hasBody = !!document.querySelector('body');
const phase = document.readyState;
const countKey = '__selftestBody_' + __REALM__;
const target = document.defaultView;
target[countKey] = (target[countKey] || 0) + 1;
const startedOnce = target[countKey] === 1;
const sandboxTarget = {};
const api = createObjectIn(sandboxTarget, { defineAs: 'api' });
const read = () => 42;
const helpersOk = sandboxTarget.api === api && cloneInto(api, target) === api
  && exportFunction(read, api, { defineAs: 'read' }) === read && api.read() === 42
  && typeof target.cloneInto === 'undefined' && typeof target.createObjectIn === 'undefined'
  && typeof target.exportFunction === 'undefined';
const check = () => {
  const ok = helpersOk && hasBody && phase === 'loading' && startedOnce && target[countKey] === 1
    && GM.info === GM_info && Object.isExtensible(GM_info) && Object.isExtensible(GM_info.script)
    && GM_info.injectInto === __REALM__ && GM_info.script.injectInto === __REALM__
    && GM_info.sandboxMode === (__REALM__ === 'page' ? 'MAIN_WORLD' : 'ISOLATED_WORLD')
    && GM_info.script.runAt === 'document-body' && GM_info.isIncognito === false
    && typeof GM.getValue === 'function' && typeof GM_getValue === 'undefined';
  record({ ok, message: ok
    ? 'body 出现后、DOMContentLoaded 前执行，后续 DOM 变更没有重复执行'
    : 'body 时机、执行次数、沙箱辅助函数或运行环境不符合预期' });
};
if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', check, { once: true });
else check();
