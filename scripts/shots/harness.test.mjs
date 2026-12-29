// Unit and real-browser strictness tests for scripts/shots/harness.mjs.
//   node --test scripts/shots/harness.test.mjs
import assert from 'node:assert/strict';
import http from 'node:http';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { after, before, describe, it } from 'node:test';
import { chromium } from 'playwright';
import {
  UnexpectedApiCallsError,
  clearUnexpectedApiCalls,
  fx,
  getUnexpectedApiCalls,
  matchRest,
  matchUpdate,
  newContext,
  restData,
} from './harness.mjs';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const HARNESS_URL = pathToFileURL(path.join(__dirname, 'harness.mjs')).href;

describe('harness fixture matching', () => {
  it('returns role-aware /private/users/current without secrets', () => {
    const deployAdmin = {
      ...fx.user,
      deploymentAdmin: true,
      allDevicesAvailable: false,
      passwordResetToken: 'secret-reset-token',
      authToken: 'secret-auth-token',
    };
    const res = matchRest('GET', '/private/users/current', '/settings', { user: deployAdmin });
    assert.equal(res.matched, true);
    assert.equal(res.data.deploymentAdmin, true);
    assert.equal(res.data.allDevicesAvailable, false);
    assert.equal(res.data.superAdmin, true);
    assert.equal('passwordResetToken' in res.data, false);
    assert.equal('authToken' in res.data, false);

    const basic = matchRest('GET', '/private/users/current', '/settings', { user: fx.user });
    assert.equal(basic.matched, true);
    assert.equal(basic.data.deploymentAdmin, undefined);
  });

  it('answers newly explicit endpoints with realistic shapes', () => {
    const summary = restData('GET', '/private/agent/v1/rollout/summary', '/settings', {
      searchParams: new URLSearchParams('targetVersion=0.1.15'),
    });
    assert.equal(summary.targetVersion, '0.1.15');
    assert.equal(summary.progress.total, fx.devices.length);
    assert.equal(summary.progress.updated, 4);
    assert.equal(summary.progress.outstanding, fx.devices.length - 4);
    assert.equal(summary.complete, false);

    const groups = restData('GET', '/private/groups/search', '/devices');
    assert.deepEqual(groups.map((g) => g.name), ['Warehouse', 'Retail', 'Field']);
    assert.equal(new Set(groups.map((g) => g.id)).size, 3);

    const enrolled = restData('GET', '/private/agent/v1/devices/enrolled', '/enroll');
    assert.deepEqual(enrolled.devices, []);
    assert.equal(typeof enrolled.serverTime, 'number');

    const bulk = restData('POST', '/private/agent/v1/bulk/commands', '/devices', {
      body: { deviceIds: [101, 102, 103] },
    });
    assert.deepEqual(bulk, { queued: 3, skipped: [] });

    const fieldCfg = restData('GET', '/private/configurations/6', '/devices/FIELD-1242');
    assert.equal(fieldCfg.id, 6);
    assert.equal(fieldCfg.name, 'Field Ops');
    assert.deepEqual(fieldCfg.applications, []);
  });

  it('rejects unmocked REST paths and wrong HTTP methods instead of silent fallbacks', () => {
    assert.equal(matchRest('GET', '/private/does-not-exist', '/').matched, false);
    assert.equal(matchRest('DELETE', '/private/users/current', '/settings').matched, false);
    assert.equal(matchRest('POST', '/private/groups/search', '/devices').matched, false);

    assert.throws(
      () => restData('GET', '/private/unmocked-endpoint', '/devices'),
      (err) => {
        assert.ok(err instanceof UnexpectedApiCallsError);
        assert.match(err.message, /GET \/private\/unmocked-endpoint/);
        assert.match(err.message, /page: \/devices/);
        return true;
      },
    );
  });

  it('matches known /update/* endpoints and rejects unknown ones', () => {
    assert.equal(matchUpdate('GET', '/update/status').matched, true);
    assert.equal(matchUpdate('POST', '/update/check').matched, true);
    assert.equal(matchUpdate('POST', '/update/auto', fx.updateStatus, { body: { auto: true } }).data.auto, true);
    assert.equal(matchUpdate('POST', '/update/apply').status, 202);
    assert.equal(matchUpdate('GET', '/update/check').matched, false);
    assert.equal(matchUpdate('GET', '/update/unknown').matched, false);
  });
});

describe('harness Playwright strict enforcement', () => {
  let server;
  let base;
  let browser;

  before(async () => {
    server = http.createServer((_req, res) => {
      res.writeHead(200, { 'content-type': 'text/html' });
      res.end('<!doctype html><html><body>ok</body></html>');
    });
    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${server.address().port}`;
    browser = await chromium.launch();
  });

  after(async () => {
    clearUnexpectedApiCalls();
    await browser?.close();
    server?.close();
  });

  it('serves role-aware /private/users/current inside a real browser context', async () => {
    const user = { ...fx.user, deploymentAdmin: true, passwordResetToken: 'hidden' };
    const context = await newContext(browser, user, { deviceScaleFactor: 1 });
    const page = await context.newPage();
    await page.goto(`${base}/settings`);
    const payload = await page.evaluate(async () => {
      const r = await fetch('/rest/private/users/current');
      return { status: r.status, body: await r.json() };
    });
    assert.equal(payload.status, 200);
    assert.equal(payload.body.status, 'OK');
    assert.equal(payload.body.data.deploymentAdmin, true);
    assert.equal('passwordResetToken' in payload.body.data, false);
    await context.close();
  });

  it('hard-fails on context.close() even when UI code catches and swallows fetch errors', async () => {
    const context = await newContext(browser, fx.user, {
      deviceScaleFactor: 1,
      scenario: 'swallowed-error-proof',
    });
    const page = await context.newPage();
    await page.goto(`${base}/devices`);
    const swallowed = await page.evaluate(async () => {
      const statuses = [];
      for (const url of ['/rest/private/missing-endpoint', '/update/missing-endpoint']) {
        try {
          const r = await fetch(url);
          statuses.push(r.status);
        } catch {
          statuses.push('caught');
        }
      }
      return statuses;
    });
    assert.deepEqual(swallowed, [501, 501]);

    await assert.rejects(
      () => context.close(),
      (err) => {
        assert.ok(err instanceof UnexpectedApiCallsError);
        assert.match(err.message, /\[rest\] GET \/private\/missing-endpoint/);
        assert.match(err.message, /\[update\] GET \/update\/missing-endpoint/);
        assert.match(err.message, /page: \/devices/);
        assert.match(err.message, /scenario: swallowed-error-proof/);
        return true;
      },
    );
    assert.equal(getUnexpectedApiCalls().length, 0);
  });

  it('forces a non-zero exit even if a consumer skips context.close() and calls process.exit(0)', () => {
    const script = `
      import http from 'node:http';
      import { chromium } from 'playwright';
      import { fx, newContext } from ${JSON.stringify(HARNESS_URL)};
      const server = http.createServer((_req, res) => res.writeHead(200, { 'content-type': 'text/html' }).end('ok'));
      await new Promise((r) => server.listen(0, '127.0.0.1', r));
      const base = 'http://127.0.0.1:' + server.address().port;
      const browser = await chromium.launch();
      const context = await newContext(browser, fx.user, { deviceScaleFactor: 1 });
      const page = await context.newPage();
      await page.goto(base + '/enroll');
      await page.evaluate(async () => { try { await fetch('/rest/private/swallowed-on-exit'); } catch {} });
      await browser.close();
      server.close();
      process.exit(0);
    `;
    const run = spawnSync(process.execPath, ['--input-type=module', '-e', script], {
      cwd: __dirname,
      encoding: 'utf8',
    });
    assert.notEqual(run.status, 0, `expected non-zero exit, got ${run.status}\nstderr: ${run.stderr}`);
    assert.match(run.stderr, /\[rest\] GET \/private\/swallowed-on-exit/);
    assert.match(run.stderr, /page: \/enroll/);
  });
});
