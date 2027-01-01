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
  isHostname,
  matchRest,
  matchUpdate,
  newContext,
  restData,
  routeApi,
  routeStaticFile,
} from './harness.mjs';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const HARNESS_URL = pathToFileURL(path.join(__dirname, 'harness.mjs')).href;

describe('harness fixture matching', () => {
  it('returns role-aware /private/users/current without secrets and refuses explicit null user', () => {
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

    const signedOut = matchRest('GET', '/private/users/current', '/login', { user: null });
    assert.equal(signedOut.matched, true);
    assert.equal(signedOut.status, 403);
    assert.equal(signedOut.data.status, 'ERROR');
    assert.equal(signedOut.data.message, 'error.permission.denied');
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

    assert.equal(matchRest('GET', '/private/applications/search', '/apps').matched, true);
    assert.equal(matchRest('GET', '/private/applications/search/chrome', '/apps').matched, true);
    assert.equal(matchRest('POST', '/private/devices/search', '/devices').matched, true);
    assert.equal(matchRest('POST', '/private/devices/101/description', '/devices/WH-SCAN-07').matched, true);
    assert.equal(matchRest('GET', '/private/agent/v1/devices/WH-SCAN-07/commands', '/devices/WH-SCAN-07').matched, true);
    assert.equal(matchRest('POST', '/private/agent/v1/devices/WH-SCAN-07/commands/414/cancel', '/devices/WH-SCAN-07').matched, true);
  });

  it('anchors fixture matchers against mutated prefixes, suffixes, extra segments, and wrong methods', () => {
    const rejected = [
      ['GET', '/public/applications/search', '/apps'],
      ['PUT', '/x/applications/versions', '/apps'],
      ['PUT', '/public/applications/android', '/apps'],
      ['GET', '/public/fdroid/search', '/apps'],
      ['GET', '/private/applications/search/a/b', '/apps'],
      ['GET', '/x/applications/configurations/1', '/apps'],
      ['GET', '/x/applications/1/versions', '/apps'],
      ['GET', '/x/applications/1', '/apps'],
      ['GET', '/private/agent/v1/devices/WH-SCAN-07/commands/413/cancel', '/devices/WH-SCAN-07'],
      ['GET', '/private/agent/v1/devices/WH-SCAN-07/commandsXYZ', '/devices/WH-SCAN-07'],
      ['GET', '/x/devices/WH-SCAN-07/telemetry', '/devices/WH-SCAN-07'],
      ['GET', '/x/devices/WH-SCAN-07/configStatus', '/devices/WH-SCAN-07'],
      ['GET', '/x/private/configurations/4', '/devices/WH-SCAN-07'],
      ['POST', '/x/devices/WH-SCAN-07/syncApps', '/devices/WH-SCAN-07'],
      ['POST', '/x/agent/v1/devices/WH-SCAN-07/commands', '/devices/WH-SCAN-07'],
      ['POST', '/x/agent/v1/devices/WH-SCAN-07/commands/414/cancel', '/devices/WH-SCAN-07'],
      ['GET', '/private/devices/search', '/devices'],
      ['POST', '/private/devices/WH-SCAN-07/description', '/devices/WH-SCAN-07'],
      ['GET', '/private/does-not-exist', '/'],
      ['DELETE', '/private/users/current', '/settings'],
      ['POST', '/private/groups/search', '/devices'],
    ];
    for (const [method, p, page] of rejected) {
      assert.equal(matchRest(method, p, page).matched, false, `expected ${method} ${p} (page ${page}) to be unmatched`);
    }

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

  it('rejects invalid configuration PUT and rollout summary inputs with server-matching errors', () => {
    for (const badBody of [null, undefined, [], 'str']) {
      const res = matchRest('PUT', '/private/configurations', '/configurations/4', { body: badBody });
      assert.equal(res.matched, true);
      assert.equal(res.status, 400);
      assert.equal(res.data.status, 'ERROR');
      assert.equal(res.data.message, 'a configuration is required');
    }

    for (const params of [null, new URLSearchParams(''), new URLSearchParams('targetVersion=   ')]) {
      const res = matchRest('GET', '/private/agent/v1/rollout/summary', '/settings', { searchParams: params });
      assert.equal(res.matched, true);
      assert.equal(res.data.status, 'ERROR');
      assert.equal(res.data.message, 'error.rollout.invalid');
    }
  });

  it('treats malformed percent-encoding as unmatched without throwing URIError', () => {
    assert.equal(matchRest('GET', '/private/devices/number/%ZZ', '/devices').matched, false);
    assert.equal(matchRest('GET', '/private/agent/v1/devices/%ZZ/configStatus', '/').matched, false);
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

  it('serves cloned role-aware /private/users/current isolated from external mutations', async () => {
    const user = {
      ...fx.user,
      deploymentAdmin: true,
      passwordResetToken: 'hidden',
      userRole: { superAdmin: true, permissions: [{ name: 'devices' }] },
    };
    const context = await newContext(browser, user, { deviceScaleFactor: 1 });
    // Mutate the caller's object after opening the context: the open context must keep its snapshot.
    user.deploymentAdmin = false;
    user.userRole.permissions.push({ name: 'tampered' });

    const page = await context.newPage();
    await page.goto(`${base}/settings`);
    const payload = await page.evaluate(async () => {
      const r = await fetch('/rest/private/users/current');
      return { status: r.status, body: await r.json() };
    });
    assert.equal(payload.status, 200);
    assert.equal(payload.body.status, 'OK');
    assert.equal(payload.body.data.deploymentAdmin, true);
    assert.deepEqual(payload.body.data.userRole.permissions, [{ name: 'devices' }]);
    assert.equal('passwordResetToken' in payload.body.data, false);
    await context.close();
  });

  it('keeps explicit null user signed out until login succeeds', async () => {
    const context = await newContext(browser, null, { deviceScaleFactor: 1 });
    const page = await context.newPage();
    await page.goto(`${base}/login`);
    const beforeLogin = await page.evaluate(async () => {
      const r = await fetch('/rest/private/users/current');
      return { status: r.status, body: await r.json() };
    });
    assert.equal(beforeLogin.status, 403);
    assert.equal(beforeLogin.body.status, 'ERROR');
    assert.equal(beforeLogin.body.data, null);

    const afterLogin = await page.evaluate(async () => {
      await fetch('/rest/public/auth/login', {
        method: 'POST',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ login: 'admin', password: 'pw' }),
      });
      const r = await fetch('/rest/private/users/current');
      return { status: r.status, body: await r.json() };
    });
    assert.equal(afterLogin.status, 200);
    assert.equal(afterLogin.body.status, 'OK');
    assert.equal(afterLogin.body.data.login, 'admin');
    await context.close();
  });

  it('matches routes by URL pathname so query strings containing /rest/ or /update/ do not misfire', async () => {
    const context = await newContext(browser, fx.user, { deviceScaleFactor: 1 });
    const page = await context.newPage();
    await page.goto(`${base}/login?next=/rest/private/users/current`);
    const res = await page.evaluate(async () => {
      const restWithUpdateQuery = await fetch('/rest/private/users/current?next=/update/irrelevant');
      const spaWithRestQuery = await fetch('/login?next=/rest/private/users/current');
      return {
        restStatus: restWithUpdateQuery.status,
        restBody: await restWithUpdateQuery.json(),
        spaStatus: spaWithRestQuery.status,
        spaText: await spaWithRestQuery.text(),
      };
    });
    assert.equal(res.restStatus, 200);
    assert.equal(res.restBody.status, 'OK');
    assert.equal(res.restBody.data.login, 'admin');
    assert.equal(res.spaStatus, 200);
    assert.match(res.spaText, /<body>ok<\/body>/);
    await context.close();
  });

  it('returns 400 on bodyless PUT /rest/private/configurations and records malformed percent-encoding as 501 miss', async () => {
    const context = await newContext(browser, fx.user, { deviceScaleFactor: 1 });
    const page = await context.newPage();
    await page.goto(`${base}/configurations/4`);
    const res = await page.evaluate(async () => {
      const badPut = await fetch('/rest/private/configurations', { method: 'PUT' });
      const badPct = await fetch('/rest/private/devices/number/%ZZ');
      return {
        putStatus: badPut.status,
        putBody: await badPut.json(),
        pctStatus: badPct.status,
      };
    });
    assert.equal(res.putStatus, 400);
    assert.equal(res.putBody.status, 'ERROR');
    assert.equal(res.putBody.message, 'a configuration is required');
    assert.equal(res.pctStatus, 501);

    await assert.rejects(
      () => context.close(),
      (err) => {
        assert.ok(err instanceof UnexpectedApiCallsError);
        assert.match(err.message, /\[rest\] GET \/private\/devices\/number\/%ZZ/);
        return true;
      },
    );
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

  it('catches immediate-close unmocked fetch without waitForEvent across 10 iterations (no override)', async () => {
    for (let i = 0; i < 10; i++) {
      const path = `/private/immediate-miss-${i}`;
      const context = await newContext(browser, fx.user, {
        deviceScaleFactor: 1,
        scenario: `immediate-close-${i}`,
      });
      const page = await context.newPage();
      await page.goto(`${base}/devices`);
      await page.evaluate((p) => { void fetch(`/rest${p}`).catch(() => {}); }, path);

      await assert.rejects(
        () => context.close(),
        (err) => {
          assert.ok(err instanceof UnexpectedApiCallsError);
          assert.match(err.message, new RegExp(`\\[rest\\] GET ${path}`));
          assert.match(err.message, new RegExp(`scenario: immediate-close-${i}`));
          return true;
        },
      );
    }
  });

  it('catches immediate-close unmocked fetch without waitForEvent across 10 iterations (15 ms delayed fallback)', async () => {
    for (let i = 0; i < 10; i++) {
      const path = `/private/delayed-miss-${i}`;
      const context = await newContext(browser, fx.user, {
        deviceScaleFactor: 1,
        scenario: `delayed-fallback-race-${i}`,
      });
      await context.route(
        (u) => u.pathname === `/rest${path}`,
        async (route) => {
          await new Promise((r) => setTimeout(r, 15));
          return route.fallback();
        },
      );
      const page = await context.newPage();
      await page.goto(`${base}/devices`);
      await page.evaluate((p) => { void fetch(`/rest${p}`).catch(() => {}); }, path);

      await assert.rejects(
        () => context.close(),
        (err) => {
          assert.ok(err instanceof UnexpectedApiCallsError);
          assert.match(err.message, new RegExp(`\\[rest\\] GET ${path}`));
          assert.match(err.message, new RegExp(`scenario: delayed-fallback-race-${i}`));
          return true;
        },
      );
    }
  });

  it('catches immediate-close unmocked XMLHttpRequest without waitForEvent', async () => {
    const context = await newContext(browser, fx.user, {
      deviceScaleFactor: 1,
      scenario: 'xhr-immediate-close',
    });
    const page = await context.newPage();
    await page.goto(`${base}/devices`);
    await page.evaluate(() => {
      const xhr = new XMLHttpRequest();
      xhr.open('GET', '/rest/private/xhr-immediate-miss');
      xhr.send();
    });

    await assert.rejects(
      () => context.close(),
      (err) => {
        assert.ok(err instanceof UnexpectedApiCallsError);
        assert.match(err.message, /\[rest\] GET \/private\/xhr-immediate-miss/);
        assert.match(err.message, /scenario: xhr-immediate-close/);
        return true;
      },
    );
  });

  it('drains delayed-fallback fetches on explicit page.close() before context.close() across 10 iterations', async () => {
    for (let i = 0; i < 10; i++) {
      const path = `/private/page-close-miss-${i}`;
      const context = await newContext(browser, fx.user, {
        deviceScaleFactor: 1,
        scenario: `page-close-race-${i}`,
      });
      await context.route(
        (u) => u.pathname === `/rest${path}`,
        async (route) => {
          await new Promise((r) => setTimeout(r, 15));
          return route.fallback();
        },
      );
      const page = await context.newPage();
      await page.goto(`${base}/devices`);
      await page.evaluate((p) => { void fetch(`/rest${p}`).catch(() => {}); }, path);
      await page.close();
      // Closing an already-closed page stays idempotent.
      await page.close();

      await assert.rejects(
        () => context.close(),
        (err) => {
          assert.ok(err instanceof UnexpectedApiCallsError);
          assert.match(err.message, new RegExp(`\\[rest\\] GET ${path}`));
          assert.match(err.message, new RegExp(`scenario: page-close-race-${i}`));
          return true;
        },
      );
    }
  });

  it('rejects malformed percent-encoding in dynamic routeApi overrides without URIError', async () => {
    const context = await newContext(browser, fx.user, {
      deviceScaleFactor: 1,
      scenario: 'malformed-dynamic-routeApi',
    });
    await routeApi(context, 'GET', /^\/rest\/private\/agent\/v1\/devices\/[^/]+\/events$/, (r) =>
      r.fulfill({ contentType: 'application/json', body: JSON.stringify({ status: 'OK', message: null, data: [{ id: 1 }] }) }));
    await routeApi(context, 'GET', /^\/rest\/private\/devices\/number\/[^/]+$/, (r) => {
      const n = decodeURIComponent(new URL(r.request().url()).pathname.split('/').pop());
      return r.fulfill({ contentType: 'application/json', body: JSON.stringify({ status: 'OK', message: null, data: { number: n } }) });
    });

    const page = await context.newPage();
    await page.goto(`${base}/devices`);
    const res = await page.evaluate(async () => {
      const validEvents = await fetch('/rest/private/agent/v1/devices/KIOSK-FRONT/events');
      const validNum = await fetch('/rest/private/devices/number/WH-SCAN-07');
      const badEvents = await fetch('/rest/private/agent/v1/devices/%ZZ/events');
      const badNum = await fetch('/rest/private/devices/number/%ZZ');
      return {
        validEvents: validEvents.status,
        validNum: validNum.status,
        badEvents: badEvents.status,
        badNum: badNum.status,
      };
    });
    assert.equal(res.validEvents, 200);
    assert.equal(res.validNum, 200);
    assert.equal(res.badEvents, 501);
    assert.equal(res.badNum, 501);

    await assert.rejects(
      () => context.close(),
      (err) => {
        assert.ok(err instanceof UnexpectedApiCallsError);
        assert.match(err.message, /\[rest\] GET \/private\/agent\/v1\/devices\/%ZZ\/events/);
        assert.match(err.message, /\[rest\] GET \/private\/devices\/number\/%ZZ/);
        return true;
      },
    );
  });

  it('scopes static kiosk file routes strictly so API paths and query strings fall through to 501', async () => {
    const context = await newContext(browser, fx.user, {
      deviceScaleFactor: 1,
      scenario: 'kiosk-static-file-scope',
    });
    const png = Buffer.from([0x89, 0x50, 0x4e, 0x47]);
    await routeStaticFile(context, /^\/files\/acme\/kiosk-[^/]+\.png$/, { contentType: 'image/png', body: png });

    const page = await context.newPage();
    await page.goto(`${base}/configurations/5`);
    const res = await page.evaluate(async () => {
      const good = await fetch('/files/acme/kiosk-bg.png');
      const restProbe = await fetch('/rest/private/files/acme/kiosk-a.png');
      const updateProbe = await fetch('/update/files/acme/kiosk-b.png', { method: 'POST' });
      const queryProbe = await fetch('/rest/private/unmocked?next=/files/acme/kiosk-c.png');
      return {
        goodStatus: good.status,
        goodType: good.headers.get('content-type'),
        restStatus: restProbe.status,
        updateStatus: updateProbe.status,
        queryStatus: queryProbe.status,
      };
    });
    assert.equal(res.goodStatus, 200);
    assert.equal(res.goodType, 'image/png');
    assert.equal(res.restStatus, 501);
    assert.equal(res.updateStatus, 501);
    assert.equal(res.queryStatus, 501);

    await assert.rejects(
      () => context.close(),
      (err) => {
        assert.ok(err instanceof UnexpectedApiCallsError);
        assert.match(err.message, /\[rest\] GET \/private\/files\/acme\/kiosk-a\.png/);
        assert.match(err.message, /\[update\] POST \/update\/files\/acme\/kiosk-b\.png/);
        assert.match(err.message, /\[rest\] GET \/private\/unmocked/);
        return true;
      },
    );
  });

  it('scopes external-host blockers strictly by hostname so API query params still fail with 501', async () => {
    const context = await newContext(browser, fx.user, {
      deviceScaleFactor: 1,
      scenario: 'external-host-blocker-scope',
    });
    await context.route((u) => isHostname(u, 'tile.openstreetmap.org'), (r) => r.abort());

    const page = await context.newPage();
    await page.goto(`${base}/devices/WH-SCAN-07`);
    const res = await page.evaluate(async () => {
      let tileAborted = false;
      try {
        await fetch('https://a.tile.openstreetmap.org/0/0/0.png');
      } catch {
        tileAborted = true;
      }
      const restProbe = await fetch('/rest/private/unmocked?next=tile.openstreetmap.org');
      const updateProbe = await fetch('/update/unmocked?next=tile.openstreetmap.org');
      return {
        tileAborted,
        restStatus: restProbe.status,
        updateStatus: updateProbe.status,
      };
    });
    assert.equal(res.tileAborted, true);
    assert.equal(res.restStatus, 501);
    assert.equal(res.updateStatus, 501);

    await assert.rejects(
      () => context.close(),
      (err) => {
        assert.ok(err instanceof UnexpectedApiCallsError);
        assert.match(err.message, /\[rest\] GET \/private\/unmocked/);
        assert.match(err.message, /\[update\] GET \/update\/unmocked/);
        assert.doesNotMatch(err.message, /openstreetmap/);
        return true;
      },
    );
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
