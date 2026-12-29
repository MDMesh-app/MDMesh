// Checks the v2 Enroll page against the fixtures.
//   node scripts/shots/v2-parity/enroll.mjs [--dist <dir>] [--shots <dir>]
// Serves a built SPA (default $TMPDIR/mdmesh-dist-v2, as compare-v2.mjs --build leaves it), drives /enroll with
// Playwright and prints one line per check. Exit code 1 when a check fails or the page logs an error.
import { chromium } from 'playwright';
import path from 'node:path';
import fs from 'node:fs';
import { fx, newContext, restData, startServer } from '../harness.mjs';
import { DIALOG, dist as DIST, pickOption, pickedValue, routeApi } from './lib.mjs';

const arg = (k, d) => {
  const i = process.argv.indexOf(k);
  return i > 0 ? process.argv[i + 1] : d;
};
const SHOTS = arg('--shots', null);

const results = [];
const check = (name, ok, extra = '') => {
  results.push({ name, ok: !!ok });
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? `  (${extra})` : ''}`);
};

const { server, base } = await startServer(DIST);
const browser = await chromium.launch();
const errors = [];

/**
 * New page with request overrides. `pick` chooses that configuration once the page is up; `oldPick` is what earlier
 * consoles stored as Enroll's pre-selected configuration (Settings offers it once; Enroll no longer reads it).
 */
async function open({ pick = null, oldPick = null, viewport = { width: 1440, height: 1120 }, theme = 'light', setup, quietNet = false } = {}) {
  const ctx = await newContext(browser, fx.user, { theme, viewport, deviceScaleFactor: 1, blockGoogleFonts: true });
  await ctx.grantPermissions(['clipboard-read', 'clipboard-write'], { origin: base });
  if (oldPick !== null) await ctx.addInitScript((v) => localStorage.setItem('mdmesh-default-config', v), oldPick);
  const mints = [];
  ctx.on('request', (r) => {
    if (r.method() === 'POST' && r.url().includes('/agent/v1/token')) mints.push(JSON.parse(r.postData() || '{}'));
  });
  if (setup) await setup(ctx);
  const page = await ctx.newPage();
  page.on('pageerror', (e) => errors.push(`pageerror: ${e.message}`));
  page.on('console', (m) => {
    if (m.type() !== 'error') return;
    if (/fonts\.(googleapis|gstatic)\.com/.test(m.location()?.url ?? '')) return; // blocked on purpose (v2 self-hosts)
    if (quietNet && m.text().startsWith('Failed to load resource')) return; // the failure this case provokes
    errors.push(`console: ${m.text()} ${m.location()?.url ?? ""}`);
  });
  await page.goto(`${base}/enroll`);
  await page.getByRole('heading', { name: 'Enroll a device' }).waitFor();
  await page.waitForTimeout(400);
  if (pick !== null) {
    await pickOption(page, cfgSelect(page), { value: pick });
    await page.waitForTimeout(700); // the choice settles (300 ms) before a token is minted for it
  }
  return { ctx, page, mints };
}
/** The Configuration select (Radix: a combobox button holding its value as data-value). */
const cfgSelect = (page) => page.getByRole('combobox', { name: 'Configuration', exact: true });
/** The visible name of a Select's option for `value` (opens the list, reads it, closes it with Escape). */
async function optionText(trigger, value) {
  await trigger.click();
  const box = trigger.page().getByRole('listbox');
  const text = await box.locator(`[role="option"][data-value="${value}"]`).textContent();
  await trigger.page().keyboard.press('Escape');
  await box.waitFor({ state: 'detached', timeout: 2000 }).catch(() => {});
  return text;
}
/** The steps sit in the "How to scan the code" disclosure: open it first. */
async function stepsText(page) {
  const how = page.locator('details.v2-enroll__how');
  if (!(await how.evaluate((d) => d.open))) await how.locator('summary').click();
  return page.locator('.v2-numsteps').innerText();
}
const tokenRoute = (body) => async (ctx) =>
  routeApi(ctx, 'POST', '/rest/private/agent/v1/token', (route) =>
    route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) }),
  );

try {
  // 1. The server default first, then a configuration with saved Wi-Fi (the board's state).
  {
    const { ctx, page, mints } = await open({ oldPick: '6' });
    const select = cfgSelect(page);
    check('the server default comes first, chosen and named', (await pickedValue(select)) === '' && (await select.innerText()).includes('Server default: Default'), await select.innerText());
    check('first mint for the server default, not the browser’s old pick', mints.length === 1 && mints[0].configurationId === undefined, JSON.stringify(mints));
    await pickOption(page, select, { value: '6' });
    await page.waitForTimeout(700);
    check('choosing Field Ops mints for it', mints.at(-1)?.configurationId === 6, JSON.stringify(mints));
    if (SHOTS) {
      fs.mkdirSync(SHOTS, { recursive: true });
      await page.screenshot({ path: path.join(SHOTS, 'enroll-default-1440-light.png') });
    }
    const sw = page.getByRole('switch', { name: 'Join Wi-Fi during setup' });
    check('Wi-Fi switch on from the configuration', (await sw.getAttribute('aria-checked')) === 'true');
    check('SSID filled from the configuration', (await page.getByLabel('Network name').inputValue()) === 'Field-Setup');
    check('password filled', (await page.getByLabel('Wi-Fi password').inputValue()) === 'field-setup-2026');
    check('security filled', (await pickedValue(page.getByRole('combobox', { name: 'Security', exact: true }))) === 'WPA');
    check('"Filled in from" note', await page.getByText('Filled in from Field Ops. Changes here only affect this code.').isVisible());
    check('password-in-QR warning', await page.getByText('The Wi-Fi password is written into the QR code.', { exact: false }).isVisible());
    const facts = page.locator('.v2-kv--facts');
    check('summary Configuration / Joins Wi-Fi / Use / Expires', /Configuration\s*Field Ops/.test(await facts.innerText()) && (await facts.innerText()).includes('Field-Setup') && (await facts.innerText()).includes('One device, then it stops working') && /in 24 hours/.test(await facts.innerText()), (await facts.innerText()).replace(/\s+/g, ' '));
    check('QR rendered with an accessible name', await page.getByRole('img', { name: 'Enrollment QR code for Field Ops' }).locator('.v2-qr__code').count() === 1);
    check('four steps, no "connect to Wi-Fi" while the code carries it', (await page.locator('.v2-numsteps li').count()) === 4 && !(await stepsText(page)).includes('Connect to Wi-Fi'));
    check('footer server + agent URLs', (await page.locator('.v2-enroll__foot').innerText()).includes(`${base}/files/agent.apk`) && (await page.locator('.v2-enroll__foot').innerText()).includes(base));
    check('debug-defaults warning (build has no release checksum)', await page.getByText('No verified agent release was found', { exact: false }).isVisible());

    // New code: mints again for the SAME configuration.
    const before = mints.length;
    await page.getByRole('button', { name: 'New code' }).click();
    await page.waitForTimeout(300);
    check('New code mints for the selected configuration', mints.length === before + 1 && mints.at(-1).configurationId === 6, JSON.stringify(mints.at(-1)));
    check('New code keeps focus on the button', await page.evaluate(() => document.activeElement?.textContent?.includes('New code')));

    // Full screen.
    await page.getByRole('button', { name: 'Full screen' }).click();
    const dlg = page.locator(DIALOG);
    await dlg.waitFor();
    check('full screen shows the code', (await dlg.locator('.v2-qr__code').count()) === 1 && (await dlg.innerText()).includes('Scan to enroll: Field Ops'));
    // The code sits in the middle of the body; in a window too short for it (a landscape phone) the body scrolls from
    // the code's top edge, none of it out of reach above.
    const qrPlace = () =>
      page.evaluate(() => {
        const body = document.querySelector('[role="dialog"] .v2-modal__body');
        const frame = body.querySelector('.v2-qr__frame');
        const last = body.lastElementChild;
        body.scrollTop = 0;
        const b = body.getBoundingClientRect();
        const f = frame.getBoundingClientRect();
        const top = f.top - b.top;
        const centred = Math.abs(f.top + f.height / 2 - (b.top + b.height / 2)) < 40;
        body.scrollTop = body.scrollHeight;
        const bottom = b.bottom - last.getBoundingClientRect().bottom;
        body.scrollTop = 0;
        const fits = f.top >= b.top && f.bottom <= b.bottom && f.top >= 0 && f.bottom <= innerHeight;
        return { top: Math.round(top), bottom: Math.round(bottom), centred, scrolls: body.scrollHeight > body.clientHeight, fits, frame: Math.round(f.height), body: Math.round(b.height), vh: innerHeight };
      });
    const roomy = await qrPlace();
    check('full screen centres the code', roomy.centred && !roomy.scrolls, JSON.stringify(roomy));
    await page.keyboard.press('Escape');
    await page.waitForTimeout(200);
    check('Escape closes full screen', !(await dlg.isVisible()));
    // Again in a short window (after Escape: a modal dialog open across a viewport resize no longer gets Escape in
    // headless Chromium, with or without this check), closed with its button.
    const size = page.viewportSize();
    await page.setViewportSize({ width: 844, height: 390 });
    await page.getByRole('button', { name: 'Full screen' }).click();
    await dlg.waitFor();
    await page.waitForTimeout(200);
    const cramped = await qrPlace();
    // The code now sizes itself to the window (min(80vh, 88vw)): it fits whole, or the body scrolls from its top edge.
    check('full screen in a short window: the whole code is in reach (fits, or scrolls from its top edge)', (cramped.scrolls || cramped.fits) && cramped.top >= 0 && cramped.bottom >= 0, JSON.stringify(cramped));
    await dlg.getByRole('button', { name: 'Close' }).click();
    await page.waitForTimeout(200);
    await page.setViewportSize(size);
    check('…and its close button closes it', !(await dlg.isVisible()));

    // Security Open hides the password and the warning.
    await pickOption(page, 'Security', { value: 'NONE' });
    check('Open hides the password field', (await page.getByLabel('Wi-Fi password').count()) === 0);
    check('Open hides the password warning', (await page.getByText('The Wi-Fi password is written', { exact: false }).count()) === 0);
    await pickOption(page, 'Security', { value: 'WPA' });

    // Editing the SSID updates the summary.
    await page.getByLabel('Network name').fill('Lobby-Staff');
    check('typed SSID shows in the summary', (await facts.innerText()).includes('Lobby-Staff'));

    // Wi-Fi off.
    await sw.click();
    check('switch off hides the Wi-Fi fields', (await page.getByLabel('Network name').count()) === 0);
    check('switch off drops "Joins Wi-Fi" from the summary', !(await facts.innerText()).includes('Joins Wi-Fi'));
    check('step 3 asks to connect to Wi-Fi when the code carries none', (await stepsText(page)).includes('Connect to Wi-Fi if the device asks'));
    await sw.click();
    check('switch on again restores the typed values', (await page.getByLabel('Network name').inputValue()) === 'Lobby-Staff');

    // Server setting: token without a configuration id, Wi-Fi left as typed.
    const n0 = mints.length;
    await pickOption(select, select, { value: '' });
    await page.waitForTimeout(700); // the choice settles (300 ms) before a token is minted for it
    check('server setting mints with no configuration id', mints.length === n0 + 1 && mints.at(-1).configurationId === undefined, JSON.stringify(mints.at(-1)));
    check('server setting leaves the Wi-Fi fields', (await page.getByLabel('Network name').inputValue()) === 'Lobby-Staff');
    check('summary names the server default', /Configuration\s*Server default/.test(await facts.innerText()), (await facts.innerText()).replace(/\s+/g, ' '));

    // A configuration without saved Wi-Fi clears the fields (as in the v0.3 console). Default has none (Retail Kiosk has one).
    await pickOption(select, select, { value: '4' });
    await page.waitForTimeout(700);
    check('configuration without Wi-Fi turns the switch off', (await sw.getAttribute('aria-checked')) === 'false');
    check('…and mints for it', mints.at(-1).configurationId === 4);

    // Token tab with arrow keys.
    await page.getByRole('tab', { name: 'QR code' }).focus();
    await page.keyboard.press('ArrowRight');
    const tokenTab = page.getByRole('tab', { name: 'Token' });
    check('arrow key selects the Token tab', (await tokenTab.getAttribute('aria-selected')) === 'true');
    const tokenField = page.getByLabel('Enrollment token');
    const tokenValue = await tokenField.inputValue();
    check('token shown in a read-only field', /^5f0c9a2e-/.test(tokenValue) && (await tokenField.getAttribute('readonly')) !== null);
    check('headless note names the extras', (await page.locator('.v2-enroll__note').innerText()).includes('com.mdmesh.ENROLL_TOKEN') && (await page.locator('.v2-enroll__note').innerText()).includes('com.mdmesh.SERVER_URL'));
    await page.getByRole('button', { name: 'Copy' }).click();
    await page.waitForTimeout(200);
    const clip = await page.evaluate(() => navigator.clipboard.readText());
    check('Copy puts the token on the clipboard', clip === tokenValue);
    check('Copy toast "Token copied"', await page.getByText('Token copied', { exact: true }).isVisible());
    const n1 = mints.length;
    await page.getByRole('button', { name: 'New token' }).click();
    await page.waitForTimeout(300);
    check('New token mints for the selected configuration', mints.length === n1 + 1 && mints.at(-1).configurationId === 4);
    check('new token value differs', (await page.getByLabel('Enrollment token').inputValue()) !== tokenValue);
    await ctx.close();
  }

  // 2. No server default: the first code is for the first configuration, never for none.
  {
    const none = { status: 'OK', message: null, data: { available: true, configurationId: null, name: null } };
    const { ctx, page, mints } = await open({
      setup: async (c) =>
        routeApi(c, 'GET', '/rest/private/settings/newDevices', (r) => r.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(none) })),
    });
    const select = cfgSelect(page);
    const first = await pickedValue(select);
    check('no server default: the first configuration is chosen', first !== '' && first !== null, String(first));
    check('…and the only code is for it', mints.length === 1 && mints[0].configurationId === Number(first), JSON.stringify(mints));
    await select.click();
    const opt = page.getByRole('listbox').locator('[role="option"][data-value=""]');
    check('"No server default" is shown and can’t be chosen', (await opt.textContent()) === 'No server default' && (await opt.getAttribute('aria-disabled')) === 'true');
    await page.keyboard.press('Escape');
    await ctx.close();
  }

  // 3. Token errors.
  {
    let unrouteToken;
    const { ctx, page } = await open({
      setup: async (c) => {
        unrouteToken = await tokenRoute({ status: 'ERROR', message: 'error.permission.denied', data: null })(c);
      },
    });
    const alert = page.getByRole('alert').filter({ hasText: 'permission' });
    check('server error shown as a sentence', await alert.isVisible());
    check('no QR while there is no token', (await page.locator('.v2-enroll .v2-qr__code').count()) === 0 && (await page.getByText('No code yet.').isVisible()));
    await unrouteToken();
    await alert.getByRole('button', { name: 'Retry' }).click();
    await page.waitForTimeout(400);
    check('Retry recovers', (await page.getByRole('alert').count()) === 0 && (await page.locator('.v2-enroll .v2-qr__code').count()) === 1);
    await ctx.close();
  }
  {
    const { ctx, page } = await open({ setup: tokenRoute({ status: 'OK', message: null, data: {} }) });
    check('missing token message', await page.getByText('The server did not return a token.').isVisible());
    await ctx.close();
  }
  {
    const { ctx, page } = await open({
      quietNet: true,
      setup: async (c) => routeApi(c, 'POST', '/rest/private/agent/v1/token', (r) => r.abort()),
    });
    check('unreachable server message', await page.getByText('Cannot reach the server.').isVisible());
    await ctx.close();
  }

  // 4. Expired token.
  {
    const { ctx, page } = await open({
      setup: tokenRoute({ status: 'OK', message: null, data: { token: 'expired-token', expiresAt: Date.now() - 1000 } }),
    });
    check('expired code withdrawn with a prompt', (await page.getByText('This code has expired. Make a new one', { exact: false }).isVisible()) && (await page.locator('.v2-enroll .v2-qr__code').count()) === 0);
    check('expired summary', (await page.locator('.v2-kv--facts').innerText()).includes('Expired'));
    await ctx.close();
  }

  // 5. Configurations fail to load.
  {
    let unrouteConfigs;
    const { ctx, page, mints } = await open({
      quietNet: true,
      setup: async (c) => {
        unrouteConfigs = await routeApi(c, 'GET', '/rest/private/configurations/search', (r) => r.fulfill({ status: 500, body: '' }));
      },
    });
    check('configurations load failure explained', await page.getByText('Couldn’t load configurations, so the code uses the server default.', { exact: false }).isVisible());
    check('…and the code is for the server default', (await pickedValue(cfgSelect(page))) === '' && mints.at(-1)?.configurationId === undefined, JSON.stringify(mints));
    await unrouteConfigs();
    await page.getByRole('button', { name: 'Retry' }).click();
    await page.waitForTimeout(400);
    check('Retry loads them', (await optionText(cfgSelect(page), '6')) === 'Field Ops');
    await ctx.close();
  }

  // 7. A slow first mint: "Making a code" until it lands; a later choice's code wins over its late answer.
  {
    let calls = 0;
    const { ctx, page, mints } = await open({
      setup: async (c) =>
        routeApi(c, 'POST', '/rest/private/agent/v1/token', async (route) => {
          const n = ++calls;
          if (n === 1) await new Promise((r) => setTimeout(r, 1800));
          const body = { status: 'OK', message: null, data: { token: n === 1 ? 'first-slow-token' : `later-token-${n}`, expiresAt: Date.now() + 86_400_000 } };
          await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) }).catch(() => {});
        }),
    });
    check('slow first mint: no code yet, "Making a code"', (await page.locator('.v2-enroll .v2-qr__code').count()) === 0 && (await page.locator('.v2-enroll__qrwait').innerText()).includes('Making a code'));
    await page.locator('.v2-enroll .v2-qr__code').waitFor({ timeout: 5000 }).catch(() => {});
    check('slow first mint: the QR appears once it lands', (await page.locator('.v2-enroll .v2-qr__code').count()) === 1 && mints.length === 1);
    // Again, but change the configuration while the first answer is still on its way.
    calls = 0;
    await page.getByRole('button', { name: 'New code' }).click(); // call 1: slow, for the server default
    await page.waitForTimeout(100);
    await pickOption(page, 'Configuration', { value: '4' });
    await page.waitForTimeout(800); // call 2 (Default) settles and lands first
    await page.getByRole('tab', { name: 'Token' }).click();
    const later = await page.getByLabel('Enrollment token').inputValue().catch(() => '');
    await page.waitForTimeout(1500); // the slow answer for the server default lands now
    const after = await page.getByLabel('Enrollment token').inputValue().catch(() => '');
    check('a late answer for the previous configuration is dropped', later === 'later-token-2' && after === 'later-token-2', `${later} → ${after}`);
    check('…and the code is for the chosen configuration', mints.at(-1)?.configurationId === 4, JSON.stringify(mints));
    await ctx.close();
  }

  // 8. Choosing quickly through the configuration select mints one token, for the option it settles on. (A Radix
  // listbox changes the value per choice, not per arrow key: three choices in a row, as fast as the pointer goes; the
  // page times each change so the check knows they came closer together than the 300 ms the choice settles in.)
  {
    const { ctx, page, mints } = await open();
    const select = cfgSelect(page);
    await select.evaluate((el) => {
      window.__changes = [];
      new MutationObserver(() => window.__changes.push({ v: el.getAttribute('data-value'), t: performance.now() })).observe(el, { attributes: true, attributeFilter: ['data-value'] });
    });
    const n0 = mints.length;
    // A pointer user's quick clicks: no waiting for the list's opening motion to settle.
    for (const v of ['1', '2', '']) {
      await select.click({ force: true });
      await page.locator(`[role="listbox"] [role="option"][data-value="${v}"]`).click({ force: true });
    }
    const changes = await page.evaluate(() => window.__changes);
    const gaps = changes.slice(1).map((c, i) => Math.round(c.t - changes[i].t));
    const last = await pickedValue(select);
    check('…the quick choices changed the value each time, under 300 ms apart', changes.map((c) => c.v).join() === '1,2,' && gaps.every((g) => g < 300), `${changes.map((c) => JSON.stringify(c.v)).join(' → ')}; gaps ${gaps.join(', ')} ms`);
    await page.waitForTimeout(900);
    check('choosing quickly through the select mints once after it settles', mints.length === n0 + 1, `${mints.length - n0} mints`);
    check('…for the option it settled on', (mints.at(-1)?.configurationId ?? '') === (last === '' ? '' : Number(last)), `${JSON.stringify(mints.at(-1))} vs ${last}`);
    check('…and its QR is up', (await page.locator('.v2-enroll .v2-qr__code').count()) === 1);
    await ctx.close();
  }

  // 9. EAP Wi-Fi saved on a configuration shows as EAP, not WPA.
  {
    const rows = restData('GET', '/private/configurations/search').map((c) => (c.id === 6 ? { ...c, wifiSecurityType: 'EAP' } : c));
    const { ctx, page } = await open({
      pick: '6',
      setup: async (c) =>
        routeApi(c, 'GET', '/rest/private/configurations/search', (r) =>
          r.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ status: 'OK', message: null, data: rows }) }),
        ),
    });
    const sec = page.getByRole('combobox', { name: 'Security', exact: true });
    check('EAP from the configuration selected', (await pickedValue(sec)) === 'EAP' && (await sec.innerText()).includes('EAP (from the configuration)'));
    check('EAP keeps the password field', (await page.getByLabel('Wi-Fi password').count()) === 1);
    check('Wi-Fi password is not autofilled from saved logins', (await page.getByLabel('Wi-Fi password').getAttribute('autocomplete')) === 'new-password');
    // The server setting no longer claims the fields came from a configuration.
    await pickOption(page, 'Configuration', { value: '' });
    await page.waitForTimeout(200);
    check('server setting drops "Filled in from"', (await page.getByText('Filled in from', { exact: false }).count()) === 0 && (await page.getByText('Changes here only affect this code.').isVisible()));
    await ctx.close();
  }

  // 6. Phone width: Enroll card first, no sideways scroll; dark keeps a white QR frame.
  {
    const { ctx, page } = await open({ pick: '6', viewport: { width: 390, height: 844 }, theme: 'dark' });
    const order = await page.locator('.v2-enroll h2').allTextContents();
    check('phone: Enroll the device comes first', order[0] === 'Enroll the device', order.join(' | '));
    const sw = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
    check('phone: no horizontal scroll', sw <= 0, `overflow ${sw}px`);
    // The code draws its own white ground (a white rect under the modules, filling the frame) instead of the frame.
    const ground = await page.locator('.v2-qr__frame').first().evaluate((frame) => {
      const rect = frame.querySelector('.v2-qr__code rect');
      if (!rect) return { fill: null };
      const f = frame.getBoundingClientRect();
      const r = rect.getBoundingClientRect();
      return { fill: getComputedStyle(rect).fill, covers: r.width >= f.width - 3 && r.height >= f.height - 3 };
    });
    check('dark: QR ground stays white', ground.fill === 'rgb(255, 255, 255)' && ground.covers, JSON.stringify(ground));
    if (SHOTS) await page.screenshot({ path: path.join(SHOTS, 'enroll-default-390-dark.png'), fullPage: true });
    await ctx.close();
  }
} finally {
  await browser.close();
  server.close();
}

for (const e of errors) console.log(`ERROR  ${e}`);
const failed = results.filter((r) => !r.ok).length;
console.log(`\n${results.length - failed}/${results.length} checks pass, ${errors.length} page errors`);
process.exit(failed || errors.length ? 1 : 0);
