// Scroll-jump check of the REAL built console against the shot fixtures: every control that swaps content below or
// around itself (segmented filters, tabs, the Table/Cards switch, toggles that fold a section, filter selects) is
// pressed with the page scrolled as far down as it goes while the control is still in view, which is where a shorter
// page pulls the scroll up. Each frame for 600 ms it records scrollY and the pressed control's top on screen.
//
//   node scripts/shots/no-jump.mjs [--dist <dir>] [--port <n>] [--only <substring>] [--reduced-motion] [--verbose]
//
// Prints one line per press (site, size, option, how far the control moved, scrollY before and after) and exits 1 if
// any pressed control moved more than 1 px (for Show more, which adds rows above itself: if the page scrolled). A move
// at a site's `known` size prints `known` with the reason and doesn't fail. The build must exist (`npm run build` in web/).
import { chromium } from 'playwright';
import { DIST, fx, newContext, restData, startServer } from './harness.mjs';

const arg = (k) => {
  const i = process.argv.indexOf(k);
  return i > 0 ? process.argv[i + 1] : undefined;
};
const dist = arg('--dist') ?? DIST;
const port = Number(arg('--port') ?? 0);
const only = arg('--only');
const verbose = process.argv.includes('--verbose');
const reducedMotion = process.argv.includes('--reduced-motion');

const SIZES = [
  { width: 1440, height: 900 },
  { width: 390, height: 844 },
];
const LIMIT_PX = 1;
const WATCH_MS = 600;

/** A fleet where one device ran commands: Recent activity's Commands filter is short, as on most servers. */
async function oneCommander(context) {
  await context.route(/\/rest\/private\/agent\/v1\/devices\/[^/]+\/events/, (route) => {
    const url = new URL(route.request().url());
    const number = decodeURIComponent(url.pathname.split('/').at(-2));
    const events = restData('GET', url.pathname.replace(/^\/rest/, ''), '/');
    const data = number === 'WH-SCAN-07' ? events : events.filter((e) => e.type !== 'commandResult');
    return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ status: 'OK', message: null, data }) });
  });
}

/** 25 devices: the Devices table has three pages of 10, the last one short. */
async function manyDevices(context) {
  const devices = Array.from({ length: 25 }, (_, i) => ({ ...fx.devices[i % fx.devices.length], id: 1000 + i, number: `PAGE-${String(i + 1).padStart(2, '0')}` }));
  await context.route(/\/rest\/private\/devices\/search/, (route) =>
    route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ status: 'OK', message: null, data: { configurations: fx.configurations, devices: { items: devices, totalItemsCount: devices.length } } }),
    }),
  );
}

/** 120 events on a device: its Activity tab shows 50 and a Show more. */
async function manyEvents(context) {
  await context.route(/\/rest\/private\/agent\/v1\/devices\/[^/]+\/events/, (route) => {
    const url = new URL(route.request().url());
    const events = restData('GET', url.pathname.replace(/^\/rest/, ''), '/');
    const data = Array.from({ length: 120 }, (_, i) => ({ ...events[i % events.length], id: 5000 + i, ts: events[i % events.length].ts - i * 60_000 }));
    return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ status: 'OK', message: null, data }) });
  });
}

/** A segmented choice; one too narrow for its options is a dropdown, where the option is picked from its listbox. */
const choice = (group) => async (page, name) => {
  const radios = page.getByRole('radiogroup', { name: group });
  if (await radios.count()) return { press: radios.getByRole('radio', { name }) };
  return { press: page.getByRole('combobox', { name: group }), pick: page.getByRole('option', { name }) };
};
const select = (label) => async (page, name) => ({ press: page.getByRole('combobox', { name: label }), pick: page.getByRole('option', { name, exact: true }) });
const tab = (list) => async (page, name) => ({ press: page.getByRole('tablist', { name: list }).getByRole('tab', { name }) });
const link = (nav) => async (page, name) => ({ press: page.getByRole('navigation', { name: nav }).getByRole('link', { name }) });
const toggle = async (page, name) => ({ press: page.getByRole('switch', { name }) });
const button = async (page, name) => ({ press: page.getByRole('button', { name, exact: true }) });
const chip = async (page, name) => ({ press: page.locator('button[aria-pressed]').filter({ hasText: name }) });

/**
 * The places a control swaps content in place. `find` gives the control to press for an option name (a RegExp where
 * the accessible name carries a count) and, for a dropdown, the option to pick; `presses` is the order, ending where
 * it started. `setup` adds route overrides. `known` maps a window width to why a move there is expected.
 */
const PAGER = 'base behaviour: the pager sits under the list it changes, and a shorter page brings it up into view';

const SITES = [
  { name: 'Overview: Recent activity', path: '/', find: choice('Filter activity'), presses: ['Commands', 'Device events', 'All'] },
  { name: 'Overview: Recent activity, one device ran commands', path: '/', setup: oneCommander, find: choice('Filter activity'), presses: ['Commands', 'Device events', 'All', 'Commands', 'All'] },
  { name: 'Devices: Status', path: '/devices', find: choice('Status'), presses: [/^Offline/, /^Needs attention/, /^Online/, /^All/] },
  { name: 'Devices: Table/Cards', path: '/devices', find: choice('View'), presses: ['Cards', 'Table'], desktop: true },
  { name: 'Apps: source tabs', path: '/apps', find: link('App source'), presses: [/^Custom APK/, /^F-Droid/, /^Library/] },
  { name: 'Apps: Table/Cards', path: '/apps', find: choice('View'), presses: ['Cards', 'Table'], desktop: true },
  { name: 'Configurations: Show', path: '/configurations', find: choice('Show'), presses: [/^Custom/, /^Built-in/, /^All/] },
  { name: 'Device: section tabs', path: '/devices/WH-SCAN-07', find: tab('Device sections'), presses: [/^Apps/, /^Activity/, /^Location/, /^Telemetry/, /^Control/] },
  { name: 'Device: event kind', path: '/devices/WH-SCAN-07?tab=activity', find: select('Kind'), presses: ['Problems', 'Commands', 'Apps', 'All'], known: { 390: 'content above: the select is as wide as its choice, so the tools row wraps differently' } },
  { name: 'Device: location range', path: '/devices/WH-SCAN-07?tab=location', find: choice('Time range'), presses: ['1h', '7d', 'All', '24h'] },
  { name: 'Configuration: kiosk mode', path: '/configurations/5', find: toggle, presses: ['Kiosk mode', 'Kiosk mode'], known: { 390: 'content above: the Apps card changes height with kiosk mode' } },
  { name: 'Enroll: method tabs', path: '/enroll', find: tab('Method'), presses: ['Token', 'QR code'] },
  { name: 'Enroll: Wi-Fi', path: '/enroll', find: toggle, presses: ['Join Wi-Fi during setup', 'Join Wi-Fi during setup'], known: { 1440: 'content above: the card adds a subtitle with Wi-Fi on', 390: 'content above: the code facts above add a Joins Wi-Fi row' } },
  { name: 'Settings: theme', path: '/settings', find: choice('Theme'), presses: ['Light', 'Match system', 'Dark'] },
  { name: 'Devices: attention chips', path: '/devices', find: chip, presses: [/configuration failed/, /configuration failed/] },
  { name: 'Devices: pagination', path: '/devices', setup: manyDevices, find: button, presses: ['Next', 'Next', 'Previous', 'Previous'], known: { 1440: PAGER, 390: PAGER } },
  { name: 'Devices: rows per page', path: '/devices', setup: manyDevices, find: select('Rows per page'), presses: ['50', '10'], desktop: true, known: { 1440: PAGER, 390: PAGER } },
  // Show more adds rows above itself: the page must not scroll, and the button goes down with the list it ends.
  { name: 'Device: show more events', path: '/devices/WH-SCAN-07?tab=activity', setup: manyEvents, find: button, presses: ['Show more'], grows: true },
];

/**
 * Scrolls the page as far down as it goes with `el` still in view and not under anything sticky, then records each
 * frame's scrollY and `el`'s top, for WATCH_MS, while `act` presses. A control the page draws again (a source's tab
 * row) is found again by its role and text.
 */
async function watch(page, el, act) {
  await el.evaluate((node) => {
    const bar = document.querySelector('.v2-mobilebar');
    const inset = (bar ? bar.getBoundingClientRect().bottom : 0) + 8;
    const top = node.getBoundingClientRect().top + window.scrollY;
    const end = document.documentElement.scrollHeight - window.innerHeight;
    window.scrollTo(0, Math.max(0, Math.min(end, top - inset)));
    // Clear of a sticky bar over it (the editor's section links): lower it on screen until a press lands on it.
    for (let i = 0; i < 30 && window.scrollY > 0; i++) {
      const r = node.getBoundingClientRect();
      const hit = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2);
      if (hit && (node === hit || node.contains(hit))) break;
      window.scrollBy(0, -24);
    }
  });
  await page.waitForTimeout(300);
  await el.evaluate((first, ms) => {
    const rec = [];
    window.__noJump = rec;
    const role = first.getAttribute('role');
    const text = first.textContent.trim();
    let node = first;
    const t0 = performance.now();
    // Read each frame as it was painted: a message posted from requestAnimationFrame arrives after that frame's
    // rendering, so what the page corrects before painting doesn't count as a move.
    const after = new MessageChannel();
    after.port1.onmessage = () => {
      if (!node.isConnected) {
        node = [...document.querySelectorAll(first.tagName)].find((n) => n.getAttribute('role') === role && n.textContent.trim() === text) ?? node;
      }
      rec.push({ t: Math.round(performance.now() - t0), y: window.scrollY, top: node.getBoundingClientRect().top, h: document.documentElement.scrollHeight });
      if (performance.now() - t0 < ms) requestAnimationFrame(tick);
    };
    const tick = () => after.port2.postMessage(0);
    tick();
  }, WATCH_MS);
  await act();
  await page.waitForTimeout(WATCH_MS + 150);
  const rec = await page.evaluate(() => window.__noJump);
  const moved = Math.max(...rec.map((r) => Math.abs(r.top - rec[0].top)));
  return { moved: Math.round(moved * 10) / 10, rec };
}

/** Clicks at the middle of `el` with the mouse, so Playwright doesn't scroll it into view first. */
async function clickAt(page, el) {
  const box = await el.boundingBox();
  if (!box) throw new Error('not on screen');
  await page.mouse.click(box.x + box.width / 2, box.y + box.height / 2);
}

const { server, base } = await startServer(dist, port);
const browser = await chromium.launch();
const failures = [];
try {
  for (const site of SITES) {
    if (only && !site.name.toLowerCase().includes(only.toLowerCase())) continue;
    for (const viewport of SIZES) {
      if (site.desktop && viewport.width < 1000) continue;
      const size = `${viewport.width}x${viewport.height}`;
      const context = await newContext(browser, fx.user, { viewport, deviceScaleFactor: 1 });
      if (site.setup) await site.setup(context);
      const page = await context.newPage();
      if (reducedMotion) await page.emulateMedia({ reducedMotion: 'reduce' });
      const errors = [];
      page.on('pageerror', (e) => errors.push(e.message));
      await page.goto(base + site.path);
      await page.waitForLoadState('networkidle');
      await page.waitForTimeout(800);
      for (const option of site.presses) {
        const label = `${site.name} @ ${size}: ${option}`;
        try {
          const { press, pick } = await site.find(page, option);
          await press.waitFor({ timeout: 5000 });
          const result = await watch(page, press, async () => {
            await clickAt(page, press);
            if (pick) await pick.click();
          });
          const { rec } = result;
          const moved = site.grows ? Math.round(Math.max(...rec.map((r) => Math.abs(r.y - rec[0].y))) * 10) / 10 : result.moved;
          const first = rec[0];
          const last = rec.at(-1);
          const known = moved > LIMIT_PX ? site.known?.[viewport.width] : undefined;
          const status = moved <= LIMIT_PX ? 'ok   ' : known ? 'known' : 'MOVED';
          const line = `${status} ${label}: moved ${moved}px, scrollY ${Math.round(first.y)} -> ${Math.round(last.y)}, page ${first.h} -> ${last.h}${known ? ` (${known})` : ''}`;
          console.log(line);
          if (verbose) {
            const changes = rec.filter((r, i) => i > 0 && (r.top !== rec[i - 1].top || r.y !== rec[i - 1].y));
            for (const r of changes.slice(0, 8)) console.log(`        ${r.t}ms scrollY ${Math.round(r.y)} top ${Math.round(r.top)} page ${r.h}`);
          }
          if (status === 'MOVED') failures.push(line);
        } catch (e) {
          const line = `FAIL  ${label}: ${e.message.split('\n')[0]}`;
          console.log(line);
          failures.push(line);
        }
      }
      if (errors.length) failures.push(`${site.name} @ ${size}: page errors: ${errors.join('; ')}`);
      await context.close();
    }
  }
} finally {
  await browser.close();
  server.close();
}
if (failures.length) {
  console.log(`\n${failures.length} failed:\n${failures.join('\n')}`);
  process.exit(1);
}
console.log('\nno pressed control moved');
