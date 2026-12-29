// Opens a page of the built console (web/dist), answered by the screenshot harness's sample data (scripts/shots), with
// the README's sample versions: shared by capture.mjs (cards) and pages.mjs (whole pages for the docs).
import fs from 'node:fs';
import path from 'node:path';
import { fx, appsFx, newContext, DIST } from '../shots/harness.mjs';
import { applyReadmeVersions, STALE } from './versions.mjs';

applyReadmeVersions(fx, appsFx); // README-only sample versions (see versions.mjs)

if (!fs.existsSync(path.join(DIST, 'index.html'))) {
  console.error('web/dist not found: run `npm run build` in web/ first (or ./generate.sh --build).');
  process.exit(1);
}

/**
 * The page at `url`, settled. `user`: who is signed in (null: nobody); `ready`: the element that says it rendered;
 * `rest`: answers by path (a glob) that replace the harness's; `from`: the local server that answers for the page's own origin, when `url` names another host.
 */
export async function openConsole(browser, url, { theme, width = 1440, height, user = fx.user, ready = '.v2-shell', from, rest = {} }) {
  const ctx = await newContext(browser, user, { theme, viewport: { width, height }, deviceScaleFactor: 2, blockGoogleFonts: true });
  if (from) {
    const { origin } = new URL(url);
    await ctx.route((u) => u.origin === origin && !/^\/(rest|update)\//.test(u.pathname), async (route) =>
      route.fulfill({ response: await route.fetch({ url: route.request().url().replace(origin, from) }) }));
  }
  for (const [spec, data] of Object.entries(rest)) {
    const [method, rawPath] = spec.includes(' ') ? spec.split(' ') : ['GET', spec];
    const exactPath = rawPath.replace(/^\*\*/, '');
    await ctx.route(
      (u) => u.pathname === exactPath,
      (route) => (route.request().method() === method
        ? route.fulfill({ json: { status: 'OK', message: null, data } })
        : route.fallback()),
    );
  }
  const page = await ctx.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.goto(url, { waitUntil: 'domcontentloaded' });
  await page.waitForSelector(ready, { timeout: 15000 });
  await page.waitForLoadState('networkidle', { timeout: 10000 }).catch(() => {});
  await page.evaluate(() => document.fonts.ready);
  await page.waitForTimeout(1000);
  if (errors.length) throw new Error(`${url}: ${errors.join('; ')}`);
  const stale = (await page.evaluate(() => document.body.innerText)).match(STALE);
  if (stale) throw new Error(`${url}: shows the fixtures' own version ${stale[0]} (extend versions.mjs)`);
  return { ctx, page };
}
