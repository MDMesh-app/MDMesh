// Layout of /devices at every width from 320 to 1280 (10px steps), in English, in French and with long names:
// the page never scrolls sideways, the table is no wider than its wrapper (or its scrolling minimum) and keeps every
// row action in view, no status mark or icon sits alone on a line, no status reason is cut, and a name breaks mid-word
// only when the word can't fit its line.
//   node scripts/shots/v2-parity/devices-layout.mjs [--dist <dir>]
import { chromium } from 'playwright';
import { fx, newContext, startServer } from '../harness.mjs';
import { dist } from './lib.mjs';

const { server, base } = await startServer(dist);
const browser = await chromium.launch();
const results = [];
const ok = (name, cond, extra = '') => results.push(`${cond ? 'PASS' : 'FAIL'} ${name}${extra ? ' — ' + extra : ''}`);

// French is the longest translation so far; "long" adds long device and configuration names to it, including one-word
// names (a German compound, a snake_case name), which can only break mid-word.
const FR = {
  'Needs attention': 'Nécessite une intervention', 'Agent too old for configuration sync': 'Agent trop ancien pour la synchronisation de la configuration',
  'Configuration failed to apply': 'Échec de l’application de la configuration', 'Apply failed': 'Échec de l’application',
  'Agent too old': 'Agent trop ancien', Online: 'En ligne', Offline: 'Hors ligne', Device: 'Appareil', Status: 'État',
  'Last seen': 'Dernier contact', Default: 'Par défaut', 'Sync now': 'Synchroniser maintenant',
};
const LONG = {
  ...FR,
  'Retail Kiosk': 'Entrepôt nord – scanners de réception', 'Field Ops': 'Opérations terrain – tablettes partagées',
  'Warehouse scanner': 'Scanner d’entrepôt de réception nord', 'Front-desk kiosk': 'Borne d’accueil du hall principal',
  Default: 'Lagerverwaltungskonfigurationsprofil', 'Lobby check-in': 'lobby_checkin_terminal_ground_floor_east',
};

/** Swaps whole text nodes as the page renders them (a translation, or the browser's translate). */
const swapText = (swap) => {
  const fix = (n) => {
    if (n.nodeType === Node.TEXT_NODE) {
      const t = swap[n.nodeValue.trim()];
      if (t) n.nodeValue = t;
    } else if (n.nodeType === Node.ELEMENT_NODE) {
      const w = document.createTreeWalker(n, NodeFilter.SHOW_TEXT);
      for (let t = w.nextNode(); t; t = w.nextNode()) fix(t);
    }
  };
  const start = () => {
    fix(document.body);
    new MutationObserver((ms) => ms.forEach((m) => (m.type === 'characterData' ? fix(m.target) : m.addedNodes.forEach(fix))))
      .observe(document.body, { subtree: true, childList: true, characterData: true });
  };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
  else start();
};

/** Runs in the page: what breaks the layout at the current width. */
const layoutFaults = () => {
  const faults = [];
  const de = document.documentElement;
  if (de.scrollWidth > de.clientWidth) faults.push(`page scrolls sideways ${de.scrollWidth}/${de.clientWidth}`);
  // A status mark or icon with no visible text beside it, on its own line.
  const alone = (box) => {
    const lines = [];
    const w = document.createTreeWalker(box, NodeFilter.SHOW_TEXT);
    for (let n = w.nextNode(); n; n = w.nextNode()) {
      if (!n.nodeValue.trim() || n.parentElement.closest('.v2-visually-hidden')) continue;
      const range = document.createRange();
      range.selectNodeContents(n);
      lines.push(...[...range.getClientRects()].filter((r) => r.width > 0));
    }
    return [...box.querySelectorAll('svg, .v2-sdot')]
      .filter((m) => !m.closest('button, input, label, .v2-visually-hidden') && !(m.tagName === 'svg' && m.parentElement.closest('.v2-sdot')))
      .map((m) => m.getBoundingClientRect())
      .filter((r) => r.width > 0 && r.height > 0 && !lines.some((t) => Math.min(t.bottom, r.bottom) > Math.max(t.top, r.top)))
      .map(() => `a mark alone in "${box.textContent.trim().slice(0, 30)}"`);
  };
  const cut = [...document.querySelectorAll('.v2-presence__reason')]
    .filter((e) => e.scrollHeight > e.clientHeight + 1 || e.scrollWidth > e.clientWidth + 1)
    .map((e) => `reason cut "${e.textContent.slice(0, 30)}"`);
  faults.push(...cut);
  const wrap = document.querySelector('.v2-tablewrap');
  const table = wrap?.querySelector('table');
  if (table) {
    const tw = table.getBoundingClientRect().width;
    const min = parseFloat(table.style.minWidth) || 0;
    if (tw > Math.max(wrap.clientWidth, min) + 0.5) faults.push(`table ${Math.round(tw)} wider than its wrapper ${wrap.clientWidth}`);
    if (wrap.clientWidth >= min) {
      const edge = wrap.getBoundingClientRect().right;
      const past = [...table.querySelectorAll('tbody td:last-child :is(button, a)')].filter((b) => b.getBoundingClientRect().right > edge + 0.5);
      if (past.length) faults.push(`${past.length} row actions past the edge`);
    }
    for (const td of table.querySelectorAll('tbody td')) faults.push(...alone(td));
    // Names break mid-word only when a word is wider than the name's line.
    for (const name of table.querySelectorAll('.v2-devid__name, .v2-cfgsync__name')) {
      const line = name.getBoundingClientRect().width;
      const w = document.createTreeWalker(name, NodeFilter.SHOW_TEXT);
      for (let n = w.nextNode(); n; n = w.nextNode()) {
        for (const m of n.nodeValue.matchAll(/\S+/g)) {
          const range = document.createRange();
          range.setStart(n, m.index);
          range.setEnd(n, m.index + m[0].length);
          const parts = [...range.getClientRects()].filter((r) => r.width > 0);
          const width = parts.reduce((sum, r) => sum + r.width, 0);
          if (parts.length > 1 && width <= line + 0.5) faults.push(`"${m[0]}" broken mid-word though it fits (${Math.round(width)}/${Math.round(line)})`);
        }
      }
    }
  } else {
    for (const card of document.querySelectorAll('.v2-devices-card')) faults.push(...alone(card));
  }
  return faults;
};

for (const [labels, swap] of [['English', null], ['French', FR], ['long', LONG]]) {
  const context = await newContext(browser, fx.user, { theme: 'light', viewport: { width: 1280, height: 900 }, deviceScaleFactor: 1, blockGoogleFonts: true });
  if (swap) await context.addInitScript(swapText, swap);
  const page = await context.newPage();
  await page.goto(`${base}/devices`);
  await page.waitForSelector('table[aria-label="Devices"] tbody tr');
  const bad = [];
  for (let width = 1280; width >= 320; width -= 10) {
    await page.setViewportSize({ width, height: 900 });
    await page.waitForSelector(width > 900 ? 'table[aria-label="Devices"] tbody tr' : '.v2-devices-card');
    await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
    const faults = await page.evaluate(layoutFaults);
    if (faults.length) bad.push(`${width}: ${[...new Set(faults)].join('; ')}`);
  }
  ok(`${labels} labels, 320-1280: fits, actions in view, no mark alone, no reason cut, no needless mid-word break`, bad.length === 0, bad.slice(0, 4).join(' | '));
  await context.close();
}

await browser.close();
server.close();
console.log(results.join('\n'));
console.log(results.filter((r) => r.startsWith('FAIL')).length ? 'SOME FAILED' : 'ALL PASS');
process.exit(results.some((r) => r.startsWith('FAIL')) ? 1 : 0);
