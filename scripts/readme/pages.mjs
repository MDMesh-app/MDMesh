// Step 3: whole pages of the console for the docs, in light and dark -> docs/readme/page-<name>-<theme>.webp.
//   node pages.mjs              every page
//   node pages.mjs enroll ...   only these
import path from 'node:path';
import sharp from 'sharp';
import { fx, startServer, DIST } from '../shots/harness.mjs';
import { OUT, THEMES, launch, closeBrowser } from './common.mjs';
import { openConsole } from './console.mjs';

const HOST = 'https://mdm.acme.example'; // the sample server's BASE_URL: at any other address the Enroll page warns
const CARD = { width: 800, height: 900, ready: '.v2-auth__card', crop: '.v2-auth__card' }; // before the console: one card
/** Pick an option in a console Select (a listbox button, not a native <select>). */
async function choose(page, label, option) {
  await page.getByLabel(label, { exact: true }).click();
  await page.getByRole('option', { name: option }).click();
  await page.waitForTimeout(800);
}

/** Settings -> Users & roles shows only when the server says it manages users. */
const ROLES = ['Administrator', 'Support', 'Viewer'].map((name, i) => ({ id: i + 2, name, superAdmin: false, permissions: [] }));
const USERS = {
  '**/rest/private/users/management': { users: true, roles: true },
  '**/rest/private/users/roles': ROLES,
  '**/rest/private/roles/all': ROLES,
  '**/rest/private/roles/permissions': [],
  '**/rest/private/users/all': [['admin', 'Operations', 0], ['maya', 'Store support', 1], ['front-desk', 'Front desk', 2]].map(([login, name, role], i) => ({
    id: i + 1, login, name, userRole: ROLES[role], allDevicesAvailable: !i, allConfigAvailable: !i, groups: [], configurations: [], editable: true,
  })),
};
const DEVICE = '/devices/WH-SCAN-07';
const tab = (name) => (p) => p.getByRole('tab', { name }).click();
/** The Location tab, once every map tile is in: a map with holes must not become the docs' picture. */
async function map(page) {
  await tab('Location')(page);
  await page.waitForFunction(() => {
    const tiles = [...document.querySelectorAll('.leaflet-tile')];
    return tiles.length > 0 && tiles.every((t) => t.classList.contains('leaflet-tile-loaded'));
  }, null, { timeout: 20000 });
}
const ONE_CARD = { width: 1440, height: 1400 };

const PAGES = [
  {
    name: 'enroll', route: '/enroll', width: 1280, height: 860,
    setup: (p) => choose(p, 'Configuration', /^Default/),
  },
  { name: 'devices', route: '/devices', width: 1280, height: 800 },
  { name: 'remote-actions', route: DEVICE, setup: tab('Control'), card: 'Remote actions', ...ONE_CARD },
  { name: 'location', route: DEVICE, setup: map, card: 'Location history', ...ONE_CARD },
  { name: 'agent-rollout', route: '/settings', card: 'Agent rollout', ...ONE_CARD },
  { name: 'configuration', route: '/configurations/4', width: 1280, height: 900 },
  { name: 'configuration-status', route: DEVICE, setup: tab('Control'), card: /^Configuration/, ...ONE_CARD },
  { name: 'kiosk', route: '/configurations/5', card: 'Kiosk', cut: 592, ...ONE_CARD },
  { name: 'users', route: '/settings', card: 'Users & roles', rest: USERS, ...ONE_CARD },
  { name: 'sign-in', route: '/login', user: null, ...CARD },
  { name: 'set-password', route: '/set-password', user: { ...fx.user, passwordReset: true, passwordResetToken: 'sample' }, ...CARD },
];

const only = process.argv.slice(2);
const pages = PAGES.filter((p) => !only.length || only.includes(p.name));
if (pages.length < only.length) throw new Error(`pages.mjs knows ${PAGES.map((p) => p.name).join(', ')}`);
const { server, base } = await startServer(DIST);
const browser = await launch();
try {
  // One at a time: the sample enrollment tokens are numbered, so the order decides which QR a picture shows.
  for (const theme of THEMES) {
    for (const { name, route, setup, crop, card, cut = 720, ...options } of pages) {
      const { ctx, page } = await openConsole(browser, HOST + route, { theme, from: base, ...options });
      await setup?.(page);
      await page.evaluate(() => document.activeElement?.blur());
      await page.waitForTimeout(400); // the focus ring fades
      const target = card ? page.locator('.v2-card').filter({ has: page.getByRole('heading', { name: card }) }).first() : crop && page.locator(crop).first();
      if (target) await target.scrollIntoViewIfNeeded();
      const box = target && (await target.boundingBox());
      const clip = box && (card
        ? { x: box.x - 16, y: box.y - 16, width: box.width + 32, height: Math.min(box.height + 32, cut) }
        : { x: 0, y: Math.max(0, box.y - 40), width: options.width, height: box.height + 104 });
      const file = path.join(OUT, `page-${name}-${theme}.webp`);
      const { size } = await sharp(await page.screenshot(clip && { clip })).webp({ quality: 82, effort: 6, smartSubsample: true }).toFile(file);
      await ctx.close();
      console.log(`wrote page-${name}-${theme}.webp`, `${Math.round(size / 1024)} KB`);
    }
  }
} finally {
  await closeBrowser();
  server.close();
}
