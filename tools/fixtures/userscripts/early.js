const page = __PAGE__;
const rooted = !!document.documentElement;
const marker = 'cx-early-' + __REALM__;
const style = GM.addStyle('#' + marker + ' { color: rgb(17, 34, 51); }');
const node = GM.addElement('span', { id: marker, textContent: 'fixture', hidden: true });
let same = false;
node.then(el => { same = el === node; });
const immediate = node.isConnected === rooted && style.isConnected === rooted && same && !node.then;
const before = document.readyState === 'loading' && !document.documentElement?.dataset.siteRan;
if (page && typeof unsafeWindow !== 'undefined') unsafeWindow.__selftestEarly = 42;

document.addEventListener('DOMContentLoaded', () => {
  let failure = before ? '' : '脚本晚于页面脚本执行';
  if (!immediate || !style.isConnected || !node.isConnected || document.querySelectorAll('#' + marker).length !== 1
      || getComputedStyle(node).color !== 'rgb(17, 34, 51)') failure = '早期挂载或样式错误';
  if (page) {
    if (!failure && typeof unsafeWindow === 'undefined') failure = 'unsafeWindow 不可用';
    // The script sees a wrapped global; unsafeWindow must expose the real page global.
    if (!failure && (unsafeWindow === globalThis || window !== globalThis)) failure = '脚本全局对象包装异常';
    if (!failure && document.documentElement.dataset.earlySeen !== 'true') failure = '页面未读到脚本提前写入的值';
    if (!failure && unsafeWindow.__selftestPage !== 41) failure = '脚本未读到页面写入的值';
  } else {
    // Read this world's real global so the wrapper cannot hide a newly added page variable.
    if (!failure && typeof document.defaultView.__selftestPage !== 'undefined') failure = '隔离环境读到了页面变量';
  }
  record({ rooted, ok: !failure, message: failure || '在站点脚本之前执行，环境检查通过' });
}, { once: true });
