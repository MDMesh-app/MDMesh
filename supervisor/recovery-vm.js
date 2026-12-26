// recovery.html's script in a vm with a stand-in DOM: supervisor/test.js runs it on stand-in statuses, and
// tests/rollback-e2e on the page and the status a real stack served (`node recovery-vm.js PAGE STATUS` prints the
// update card's title, then its HTML).

/** `html` is recovery.html. /update/status answers `status()` (the whole status or the public view, as the caller
 *  chooses); POST /update/rollback runs `onRollback()` and answers 202. `el(id)` is the element with that id;
 *  `settle()` lets the page's fetches finish; `fetches` lists each one's [url, options]; `tick()` polls again. */
function recoveryVm(html, status, onRollback = () => {}) {
  const script = html.match(/<script>([\s\S]*)<\/script>/)[1];
  const els = {};
  const el = (id) => (els[id] ||= { id, value: '', disabled: false, textContent: '', innerHTML: '', className: '', style: {} });
  const fetches = [];
  const fetch = async (url, opt) => {
    fetches.push([url, opt]);
    if (url === '/update/rollback' && opt && opt.method === 'POST') { onRollback(); return { status: 202, json: async () => ({}) }; }
    return { status: 200, json: async () => status() };
  };
  const document = { getElementById: el, body: { setAttribute() {} } };
  const page = { document, fetch, confirm: () => true, setInterval: () => 0 };
  require('vm').runInNewContext(script, page);
  const settle = async () => { for (let i = 0; i < 20; i++) await new Promise((r) => setImmediate(r)); };
  return { el, settle, fetches, tick: () => page.tick() };
}

module.exports = { recoveryVm };

if (require.main === module) {
  const fs = require('fs');
  const [page, status] = process.argv.slice(2).map((f) => fs.readFileSync(f, 'utf8'));
  const { el, settle } = recoveryVm(page, () => JSON.parse(status));
  settle().then(() => console.log(`${el('applytitle').textContent}\n${el('apply').innerHTML}`));
}
