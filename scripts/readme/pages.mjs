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

const PAGES = [
  {
    name: 'enroll', route: '/enroll', width: 1280, height: 860,
    setup: (p) => choose(p, 'Configuration', /^Default/),
  },
  { name: 'sign-in', route: '/login', user: null, ...CARD },
  { name: 'set-password', route: '/set-password', user: { ...fx.user, passwordReset: true, passwordResetToken: 'sample' }, ...CARD },
];

const only = process.argv.slice(2);
const pages = PAGES.filter((p) => !only.length || only.includes(p.name));
if (pages.length < only.length) throw new Error(`pages.mjs knows ${PAGES.map((p) => p.name).join(', ')}`);
const { server, base } = await startServer(DIST);
const browser = await launch();
try {
  // One theme beside the other, a page at a time in each.
  await Promise.all(THEMES.map(async (theme) => {
    for (const { name, route, setup, crop, ...options } of pages) {
      const { ctx, page } = await openConsole(browser, HOST + route, { theme, from: base, ...options });
      await setup?.(page);
      await page.evaluate(() => document.activeElement?.blur());
      await page.waitForTimeout(400); // the focus ring fades
      const box = crop && (await page.locator(crop).first().boundingBox());
      const clip = box && { x: 0, y: Math.max(0, box.y - 40), width: options.width, height: box.height + 104 };
      const file = path.join(OUT, `page-${name}-${theme}.webp`);
      const { size } = await sharp(await page.screenshot(clip && { clip })).webp({ quality: 82, effort: 6, smartSubsample: true }).toFile(file);
      await ctx.close();
      console.log(`wrote page-${name}-${theme}.webp`, `${Math.round(size / 1024)} KB`);
    }
  }));
} finally {
  await closeBrowser();
  server.close();
}
