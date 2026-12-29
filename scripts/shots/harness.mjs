// Shared plumbing for the screenshot scripts (capture.mjs, compare-v2.mjs, v2-parity/): a static server for the built SPA and
// a Playwright browser context whose REST and /update calls are answered from fixtures.mjs.
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  buildAppsFixtures,
  buildDeviceDetailFixtures,
  buildEnrollFixtures,
  buildFixtures,
  buildOverviewFixtures,
  appsRest,
  configurationsFixtures,
  deviceDetailRest,
} from './fixtures.mjs';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(__dirname, '../..');
export const DIST = path.resolve(__dirname, '../../web/dist');
// SHOTS_EPOCH (whole seconds; scripts/readme/generate.sh sets it) fixes the start of the clock: the fixtures are
// built around it and every page's clock starts there, so a rerun gives the same shots. Unset, both use the current time.
const EPOCH = process.env.SHOTS_EPOCH;
if (EPOCH !== undefined && !/^\d+$/.test(EPOCH)) throw new Error(`SHOTS_EPOCH must be whole seconds (got '${EPOCH}')`);
const NOW = EPOCH === undefined ? undefined : Number(EPOCH) * 1000;
export const fx = buildFixtures(NOW);
const fxOverview = buildOverviewFixtures(NOW); // v2 overview fixtures
const cfx = configurationsFixtures(fx); // v2 configurations fixtures
const efx = buildEnrollFixtures(fx, NOW); // v2 enroll fixtures
const deviceDetailFx = buildDeviceDetailFixtures(fx, NOW); // v2 device-detail fixtures
export const appsFx = buildAppsFixtures(fx); // v2 apps fixtures
// The server's base.url rides on every configuration row (getServerBaseUrl): hosted-file detection needs it.
for (const c of fx.configList) c.baseUrl ??= appsFx.baseUrl;
// One /configurations/search answer for every page: the configurations page's full rows with Enroll's saved Wi-Fi
// merged in where a row has none (Field Ops).
const configRows = cfx.configs.map((c) => (c.wifiSSID ? c : { ...c, ...efx.wifi[c.id] }));

// ---- tiny static server for the SPA (with history fallback to index.html) ----
const MIME = {
  '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json',
  '.png': 'image/png', '.svg': 'image/svg+xml', '.ico': 'image/x-icon', '.woff2': 'font/woff2',
  '.woff': 'font/woff', '.map': 'application/json', '.webmanifest': 'application/manifest+json',
};
export function serve(dist = DIST) {
  return http.createServer((req, res) => {
    let urlPath;
    try {
      urlPath = decodeURIComponent(req.url.split('?')[0]);
    } catch {
      res.writeHead(400).end('bad request');
      return;
    }
    let file = path.join(dist, urlPath);
    if (!fs.existsSync(file) || fs.statSync(file).isDirectory()) {
      const ext = path.extname(urlPath);
      file = ext && ext !== '.html' ? file : path.join(dist, 'index.html'); // SPA fallback
    }
    if (!fs.existsSync(file)) { res.writeHead(404).end('not found'); return; }
    res.writeHead(200, { 'content-type': MIME[path.extname(file)] || 'application/octet-stream' });
    fs.createReadStream(file).pipe(res);
  });
}

/** Starts the static server on `port` (default: a free one); resolves to { server, base }. */
export async function startServer(dist = DIST, port = 0) {
  const server = serve(dist);
  await new Promise((resolve, reject) => {
    server.once('error', reject); // e.g. "listen EADDRINUSE: address already in use 127.0.0.1:<port>"
    server.listen(port, '127.0.0.1', resolve);
  });
  return { server, base: `http://127.0.0.1:${server.address().port}` };
}

// ---- unexpected/unmocked API tracking (hard-fail instead of silent {} / [] fallbacks) ----
const defaultConsumer = () => (process.argv[1] ? path.relative(REPO_ROOT, path.resolve(process.argv[1])) : '<inline>');
const IN_FLIGHT_DRAIN_MS = 2000;

export function formatUnexpectedApiCalls(misses) {
  const counts = new Map();
  for (const m of misses) {
    const key = `${m.kind}\0${m.method}\0${m.path}\0${m.page ?? ''}\0${m.scenario ?? ''}\0${m.consumer ?? ''}`;
    const entry = counts.get(key);
    if (entry) entry.count += 1;
    else counts.set(key, { ...m, count: 1 });
  }
  const lines = [...counts.values()].map((m) => {
    const where = [
      m.page ? `page: ${m.page}` : '',
      m.scenario ? `scenario: ${m.scenario}` : '',
      m.consumer ? `consumer: ${m.consumer}` : '',
    ].filter(Boolean).join(', ');
    const times = m.count > 1 ? ` ×${m.count}` : '';
    return `  - [${m.kind}] ${m.method} ${m.path}${times}${where ? ` (${where})` : ''}`;
  });
  return [
    `Unexpected unmocked API request(s) in scripts/shots/harness.mjs (${misses.length} total, ${counts.size} unique):`,
    ...lines,
    'Add an explicit fixture in scripts/shots/harness.mjs or a route override in the caller.',
  ].join('\n');
}

export class UnexpectedApiCallsError extends Error {
  constructor(misses) {
    super(formatUnexpectedApiCalls(misses));
    this.name = 'UnexpectedApiCallsError';
    this.misses = [...misses];
  }
}

const unreportedMisses = [];
let exitHookInstalled = false;

function installExitHook() {
  if (exitHookInstalled) return;
  exitHookInstalled = true;
  process.on('exit', (code) => {
    if (unreportedMisses.length === 0) return;
    process.stderr.write(`${formatUnexpectedApiCalls(unreportedMisses)}\n`);
    if (code === 0) process.exitCode = 1;
  });
}

function markReported(misses) {
  const set = new Set(misses);
  for (let i = unreportedMisses.length - 1; i >= 0; i--) {
    if (set.has(unreportedMisses[i])) unreportedMisses.splice(i, 1);
  }
}

export function getUnexpectedApiCalls() {
  return [...unreportedMisses];
}

export function clearUnexpectedApiCalls() {
  unreportedMisses.length = 0;
}

export function assertNoUnexpectedApiCalls() {
  if (unreportedMisses.length === 0) return;
  const misses = unreportedMisses.splice(0, unreportedMisses.length);
  throw new UnexpectedApiCallsError(misses);
}

// ---- map an intercepted request to its fixture (envelope-wrapped for /rest) ----
const ok = (data) => ({ status: 'OK', message: null, data });
const ERROR_ENVELOPE = Symbol('error envelope');
const errorEnvelope = (message) => ({ [ERROR_ENVELOPE]: true, status: 'ERROR', message, data: null });
/** restData's answer for a call the server refuses: sent as an ERROR envelope (error.permission.denied). */
const DENIED = errorEnvelope('error.permission.denied');
const envelopeFor = (data) => (data && typeof data === 'object' && data[ERROR_ENVELOPE]
  ? { status: 'ERROR', message: data.message, data: null }
  : ok(data));
const deviceListView = { configurations: fx.configurations, devices: { items: fx.devices, totalItemsCount: fx.devices.length } };

/** Safely decode a single URL path segment; returns null on malformed percent-encoding. */
function decodeSegment(raw) {
  try {
    return decodeURIComponent(raw);
  } catch {
    return null;
  }
}

/** True when `url.hostname` equals `host` or is a subdomain of `host` (never matches query strings or paths). */
export function isHostname(url, host) {
  return url.hostname === host || url.hostname.endsWith(`.${host}`);
}

/** True when every path segment has valid percent-encoding (rejects malformed sequences like %ZZ). */
export function hasValidPercentEncoding(pathname) {
  for (const seg of pathname.split('/')) {
    if (seg && decodeSegment(seg) === null) return false;
  }
  return true;
}

/**
 * Registers an exact-pathname, method-checked Playwright route so consumer overrides never swallow
 * unrelated API paths, wrong HTTP methods, or malformed percent-encoded paths (which must fall
 * through to the harness's strict 501). Returns an async function that unroutes only this override.
 */
export async function routeApi(target, method, pathOrRe, handler) {
  const methods = Array.isArray(method) ? method : [method];
  const matchPath = typeof pathOrRe === 'string'
    ? (u) => u.pathname === pathOrRe && hasValidPercentEncoding(u.pathname)
    : (u) => pathOrRe.test(u.pathname) && hasValidPercentEncoding(u.pathname);
  const wrapped = (route) => (methods.includes(route.request().method()) ? handler(route) : route.fallback());
  await target.route(matchPath, wrapped);
  return () => target.unroute(matchPath, wrapped);
}

/**
 * Registers a GET-only static asset route scoped strictly by URL pathname and valid percent-encoding
 * so static file mocks cannot shadow /rest/ or /update/ API endpoints or match query-string values.
 */
export async function routeStaticFile(target, pathOrRe, file) {
  return routeApi(target, 'GET', pathOrRe, (route) => route.fulfill({ status: 200, ...file }));
}

/** Clone a user snapshot and strip secrets GET /private/users/current never returns, keeping role flags intact. */
function sanitizeUser(u) {
  if (!u || typeof u !== 'object') return null;
  const copy = structuredClone(u);
  delete copy.passwordResetToken;
  delete copy.authToken;
  return copy;
}

function rolloutSummaryFor(targetVersion) {
  const total = fx.devices.length;
  const updated = fx.devices.filter((d) => d.agentVersion === targetVersion).length;
  return {
    targetVersion,
    progress: { total, updated, pending: 0, outstanding: total - updated, ineligible: 0 },
    complete: total > 0 && updated === total,
  };
}

/**
 * Matches one REST call against explicit fixtures. Returns `{ matched: true, data, status? }` when a fixture owns
 * the endpoint, or `{ matched: false }` when the call is unexpected (never silently falls back to `{}` or `[]`).
 * `page` is the pathname of the page that made the request (from the request's frame): page blocks that override
 * shared answers with page-specific data apply only on their own page.
 */
export function matchRest(method, p, page = '', { user = fx.user, searchParams = null, body = null } = {}) {
  // Reject malformed percent-encoding anywhere in path segments so callers never hit uncaught URIError.
  if (!hasValidPercentEncoding(p)) return { matched: false };

  // --- v2 device-detail fixtures --- (its telemetry, configStatus and command history are for the detail page only)
  if (/^\/devices\/[^/]+$/.test(page)) {
    const r = deviceDetailRest(method, p, deviceDetailFx);
    if (r !== undefined) return { matched: true, data: r };
  }
  // --- end v2 device-detail fixtures ---

  // --- v2 configurations + enroll fixtures --- (full configuration rows: the editor's fields plus Enroll's Wi-Fi)
  if (method === 'GET' && p === '/private/configurations/search') return { matched: true, data: configRows };
  // The same configurations' ids and names (LookupItem), as the server's /list answers: Deploy's picker.
  if (method === 'GET' && p === '/private/configurations/list') {
    return { matched: true, data: configRows.map(({ id, name }) => ({ id, name })) };
  }
  if (method === 'GET' && /^\/private\/configurations\/applications\/\d+$/.test(p)) {
    return { matched: true, data: cfx.appsFor(Number(p.split('/').pop())) };
  }
  if (method === 'GET' && p === '/private/agent/v1/configurations/syncSummary') {
    return { matched: true, data: page.startsWith('/configurations') ? cfx.syncSummary : fxOverview.syncSummary };
  }
  {
    const m = p.match(/^\/private\/configurations\/(\d+)$/);
    if (method === 'GET' && m) {
      // An unknown id is "permission denied" on the server (see envelopeFor).
      const id = Number(m[1]);
      const row = configRows.find((c) => c.id === id);
      if (!row) return { matched: true, data: DENIED };
      return { matched: true, data: page.startsWith('/configurations') ? { ...row, ...cfx.fullExtras(id) } : { ...row, applications: [] } };
    }
    if (method === 'DELETE' && m) return { matched: true, data: null };
  }
  if (method === 'PUT' && p === '/private/configurations') {
    if (!body || typeof body !== 'object' || Array.isArray(body)) {
      return { matched: true, status: 400, data: errorEnvelope('a configuration is required') };
    }
    return { matched: true, data: { ...body, id: body.id ?? 100 } };
  }
  if (method === 'PUT' && p === '/private/configurations/copy') return { matched: true, data: null };
  {
    const m = p.match(/^\/private\/configurations\/(\d+)\/usage$/);
    if (method === 'GET' && m) {
      const id = Number(m[1]);
      const devices = fx.devices.filter((d) => d.configurationId === id).length;
      return { matched: true, data: { devices, wiped: 0, newDevices: id === efx.newDevices.configurationId, codes: 0, codesUntil: null } };
    }
  }
  if (method === 'POST' && p === '/private/agent/v1/token') return { matched: true, data: efx.token() };
  if (method === 'GET' && p === '/private/agent/v1/devices/enrolled') {
    return { matched: true, data: { devices: [], serverTime: NOW ?? Date.now() } };
  }
  // The configuration for new devices (Settings, Enroll).
  if (p === '/private/settings/newDevices' && (method === 'GET' || method === 'PUT')) {
    return { matched: true, data: method === 'GET' ? efx.newDevices : null };
  }
  // --- end v2 configurations + enroll fixtures ---

  // --- v2 apps fixtures ---
  {
    const r = appsRest(method, p, appsFx);
    if (r !== undefined) return { matched: true, data: r };
  }
  // --- end v2 apps fixtures ---

  // --- auth & current user ---
  if (method === 'GET' && p === '/public/auth/options') return { matched: true, data: fx.authOptions };
  if (method === 'POST' && p === '/public/auth/login') return { matched: true, data: fx.user };
  if (method === 'POST' && p === '/public/auth/logout') return { matched: true, data: null };
  if (method === 'POST' && p === '/public/passwordReset/reset') return { matched: true, data: {} };
  if (method === 'GET' && p === '/private/users/current') {
    if (user === null) return { matched: true, status: 403, data: DENIED };
    return { matched: true, data: sanitizeUser(user) };
  }
  if (method === 'PUT' && p === '/private/users/current') return { matched: true, data: null };

  // --- groups, devices & agent v1 ---
  if (method === 'GET' && p === '/private/groups/search') return { matched: true, data: fx.groups };
  {
    const m = p.match(/^\/private\/devices\/number\/([^/]+)$/);
    if (method === 'GET' && m) {
      const number = decodeSegment(m[1]);
      if (number === null) return { matched: false };
      return { matched: true, data: fx.devices.find((d) => d.number === number) ?? null };
    }
  }
  if (method === 'POST' && p === '/private/devices/search') return { matched: true, data: deviceListView };
  if (method === 'PUT' && p === '/private/devices') return { matched: true, data: null };
  if (method === 'POST' && p === '/private/devices/deleteBulk') return { matched: true, data: null };
  if (method === 'POST' && /^\/private\/devices\/\d+\/description$/.test(p)) return { matched: true, data: null };
  if (method === 'GET' && p === '/private/devices/agentVersions') {
    return { matched: true, data: [...new Set(fx.devices.map((d) => d.agentVersion).filter(Boolean))] };
  }
  if (method === 'POST' && p === '/private/agent/v1/bulk/sync') return { matched: true, data: { woken: 2, notConnected: 0, skipped: 0 } };
  if (method === 'POST' && p === '/private/agent/v1/bulk/commands') {
    return { matched: true, data: { queued: Array.isArray(body?.deviceIds) ? body.deviceIds.length : 0, skipped: [] } };
  }
  if (method === 'POST' && /^\/private\/agent\/v1\/devices\/[^/]+\/sync$/.test(p)) {
    return { matched: true, data: { connected: !!fx.state.wsConnected, powerMode: fx.state.powerMode } };
  }
  if (method === 'GET' && /^\/private\/agent\/v1\/devices\/[^/]+\/state$/.test(p)) return { matched: true, data: fx.state };
  if (method === 'GET' && /^\/private\/agent\/v1\/devices\/[^/]+\/telemetry$/.test(p)) return { matched: true, data: fx.telemetry };
  if (method === 'GET' && /^\/private\/agent\/v1\/devices\/[^/]+\/events$/.test(p)) return { matched: true, data: fx.events };
  if (method === 'GET' && /^\/private\/agent\/v1\/devices\/[^/]+\/locations$/.test(p)) return { matched: true, data: fx.locations };
  {
    const m = p.match(/^\/private\/agent\/v1\/devices\/([^/]+)\/configStatus$/);
    if (method === 'GET' && m) {
      const id = decodeSegment(m[1]);
      if (id === null) return { matched: false };
      return { matched: true, data: fxOverview.configStatus[id] ?? null };
    }
  }
  if (method === 'GET' && /^\/private\/agent\/v1\/devices\/[^/]+\/commands$/.test(p)) return { matched: true, data: [] };
  if (method === 'POST' && /^\/private\/agent\/v1\/devices\/[^/]+\/commands$/.test(p)) {
    return { matched: true, data: { id: 413, status: 'pending' } };
  }
  if (method === 'GET' && p === '/private/agent/v1/rollout/active') return { matched: true, data: fx.activeRollout };
  if (method === 'GET' && p === '/private/agent/v1/rollout/summary') {
    const targetVersion = searchParams?.get('targetVersion')?.trim();
    if (!targetVersion) return { matched: true, data: errorEnvelope('error.rollout.invalid') };
    return { matched: true, data: rolloutSummaryFor(targetVersion) };
  }

  return { matched: false };
}

/**
 * The fixture answer for one REST call; throws `UnexpectedApiCallsError` if no explicit fixture matches.
 */
export function restData(method, p, page = '', opts = {}) {
  const result = matchRest(method, p, page, opts);
  if (!result.matched) {
    throw new UnexpectedApiCallsError([{ kind: 'rest', method, path: p, page, consumer: defaultConsumer() }]);
  }
  return result.data;
}

/** Matches one supervisor `/update/*` call against explicit fixtures. */
export function matchUpdate(method, p, updateStatus = fx.updateStatus, { body = null } = {}) {
  if (method === 'GET' && p === '/update/status') return { matched: true, status: 200, data: updateStatus };
  if (method === 'POST' && p === '/update/check') {
    return { matched: true, status: 200, data: { ...updateStatus, checkedAt: NOW ?? Date.now() } };
  }
  if (method === 'POST' && p === '/update/auto') return { matched: true, status: 200, data: { auto: !!body?.auto } };
  if (method === 'POST' && p === '/update/apply') return { matched: true, status: 202, data: { started: true } };
  return { matched: false };
}

/**
 * The What's new dialog (web/src/whatsnew) opens once per version after an upgrade, and the stored sign-in below
 * looks like one: by default each context has seen every version in CHANGELOG.md, the fixtures' and a dev build's
 * Unreleased, so no page opens with it, whatever VITE_APP_VERSION the build has. `whatsNewSeen: []` leaves it to the
 * console (v2-parity/settings.mjs).
 */
const WHATS_NEW_SEEN = [
  ...fs.readFileSync(path.resolve(__dirname, '../../CHANGELOG.md'), 'utf8').matchAll(/^## v(\d+\.\d+\.\d+)/gm),
].map((m) => m[1]).concat(fx.updateStatus.current, 'unreleased');

/**
 * Browser context with the theme (+ auth when given) seeded before any app script runs and the SPA's API calls
 * answered from fixtures. Any unexpected/unmocked `/rest/**` or `/update/**` request is recorded and causes
 * `context.close()` (and process exit if `context.close()` was skipped) to hard-fail even if UI code swallows the
 * fetch error. Options: theme 'light' | 'dark' (default dark), viewport, deviceScaleFactor, blockGoogleFonts (the
 * console self-hosts IBM Plex: a broken bundled file must not hide behind Google's copy), whatsNewSeen (the What's
 * new versions marked seen, above), updateStatus (the supervisor's /update/status: one of fixtures.mjs
 * updateScenarios, or the default), and scenario (optional label for miss diagnostics).
 */
export async function newContext(
  browser,
  user = fx.user,
  {
    theme = 'dark',
    viewport = { width: 1440, height: 900 },
    deviceScaleFactor = 2,
    blockGoogleFonts = false,
    whatsNewSeen = WHATS_NEW_SEEN,
    updateStatus = fx.updateStatus,
    scenario = '',
  } = {},
) {
  installExitHook();
  // Snapshot the user object at context creation so external mutations never leak into an open context,
  // while preserving explicit `null` as signed-out.
  let currentUser = user === null ? null : structuredClone(user);
  let pendingLoginSync = null;

  // The host's locale and time zone would change every formatted date and number.
  const context = await browser.newContext({ viewport, deviceScaleFactor, locale: 'en-US', timezoneId: 'UTC' });
  const consumer = defaultConsumer();
  const contextMisses = [];
  let reportedOnClose = false;
  const recordMiss = (miss) => {
    contextMisses.push(miss);
    unreportedMisses.push(miss);
  };
  context.unexpectedApiCalls = contextMisses;

  const framePage = (req) => {
    try { return new URL(req.frame().url()).pathname; } catch { return ''; }
  };
  const jsonBody = (req) => {
    try { return req.postDataJSON(); } catch { return null; }
  };

  // Track in-flight /rest/ and /update/ requests (both in Node and inside pages) so page.close() and
  // context.close() drain or record them deterministically even when teardown races ahead of CDP request events.
  const inFlight = new Map();
  const settledRequests = new WeakSet();
  const requestWaiters = new Set();
  const waitForRequestOr = (ms) => new Promise((resolve) => {
    const wake = () => {
      clearTimeout(t);
      requestWaiters.delete(wake);
      resolve();
    };
    const t = setTimeout(wake, ms);
    requestWaiters.add(wake);
  });
  const markSettled = (req) => {
    settledRequests.add(req);
    const entry = inFlight.get(req);
    if (entry) {
      inFlight.delete(req);
      entry.resolve();
    }
  };
  const requestPage = (req) => {
    try { return req.frame().page(); } catch { return null; }
  };
  context.on('request', (req) => {
    let url;
    try { url = new URL(req.url()); } catch { return; }
    const kind = url.pathname.startsWith('/rest/') ? 'rest' : url.pathname.startsWith('/update/') ? 'update' : null;
    if (!kind || settledRequests.has(req)) return;
    let resolve;
    const done = new Promise((r) => { resolve = r; });
    inFlight.set(req, {
      req,
      pageObj: requestPage(req),
      kind,
      method: req.method(),
      url,
      path: kind === 'rest' ? url.pathname.replace(/^\/rest/, '') : url.pathname,
      page: framePage(req),
      body: jsonBody(req),
      done,
      resolve,
    });
    for (const wake of [...requestWaiters]) wake();
  });
  context.on('requestfinished', markSettled);
  context.on('requestfailed', markSettled);
  // Keep currentUser in sync when a consumer override answers login/logout (e.g. v2-parity/auth.mjs).
  context.on('response', (resp) => {
    let url;
    try { url = new URL(resp.url()); } catch { return; }
    if (resp.request().method() === 'POST' && url.pathname === '/rest/public/auth/login' && resp.status() === 200) {
      pendingLoginSync = resp.json()
        .then((body) => {
          if (body?.status === 'OK' && body.data && typeof body.data === 'object') {
            currentUser = structuredClone(body.data);
          }
        })
        .catch(() => {});
    } else if (resp.request().method() === 'POST' && url.pathname === '/rest/public/auth/logout' && resp.status() === 200) {
      currentUser = null;
    }
  });

  if (NOW !== undefined) await context.clock.install({ time: NOW });
  if (blockGoogleFonts) {
    await context.route(
      (u) => isHostname(u, 'fonts.googleapis.com') || isHostname(u, 'fonts.gstatic.com'),
      (route) => route.abort(),
    );
  }
  await context.addInitScript(({ u, t, seen }) => {
    if (u) localStorage.setItem('hmdm.admin.user', JSON.stringify(u));
    localStorage.setItem('mdmesh-theme', t);
    for (const v of seen) localStorage.setItem(`mdmesh-whatsnew:${v}`, 'seen');
    if (globalThis.__mdmeshHarnessTracker) return;
    const tracker = { nextId: 1, pending: new Map() };
    Object.defineProperty(globalThis, '__mdmeshHarnessTracker', { value: tracker, configurable: true });
    const parseApi = (input) => {
      try {
        const raw = typeof input === 'string'
          ? input
          : input instanceof URL
            ? input.href
            : input && typeof input === 'object' && typeof input.url === 'string'
              ? input.url
              : null;
        if (!raw) return null;
        const url = new URL(raw, location.href);
        const kind = url.pathname.startsWith('/rest/')
          ? 'rest'
          : url.pathname.startsWith('/update/')
            ? 'update'
            : null;
        if (!kind) return null;
        return {
          kind,
          path: kind === 'rest' ? url.pathname.replace(/^\/rest/, '') : url.pathname,
          search: url.search,
          page: location.pathname,
        };
      } catch {
        return null;
      }
    };
    const origFetch = globalThis.fetch;
    if (typeof origFetch === 'function') {
      globalThis.fetch = function (input, init) {
        const info = parseApi(input);
        if (!info) return origFetch.apply(this, arguments);
        const method = String(
          (init && init.method) || (input && typeof input === 'object' && input.method) || 'GET',
        ).toUpperCase();
        const id = tracker.nextId++;
        tracker.pending.set(id, { id, ...info, method });
        const done = () => tracker.pending.delete(id);
        let p;
        try {
          p = origFetch.apply(this, arguments);
        } catch (err) {
          done();
          throw err;
        }
        Promise.resolve(p).then(done, done);
        return p;
      };
    }
    if (typeof XMLHttpRequest === 'function') {
      const origOpen = XMLHttpRequest.prototype.open;
      const origSend = XMLHttpRequest.prototype.send;
      XMLHttpRequest.prototype.open = function (method, url, ...rest) {
        this.__mdmeshHarnessReq = { method: String(method || 'GET').toUpperCase(), url };
        return origOpen.call(this, method, url, ...rest);
      };
      XMLHttpRequest.prototype.send = function (...args) {
        const reqInfo = this.__mdmeshHarnessReq;
        const info = reqInfo ? parseApi(reqInfo.url) : null;
        if (!info) return origSend.apply(this, args);
        const id = tracker.nextId++;
        tracker.pending.set(id, { id, ...info, method: reqInfo.method });
        const done = () => tracker.pending.delete(id);
        this.addEventListener('loadend', done, { once: true });
        try {
          return origSend.apply(this, args);
        } catch (err) {
          done();
          throw err;
        }
      };
    }
  }, { u: currentUser, t: theme, seen: whatsNewSeen });

  const isRestPath = (url) => url.pathname.startsWith('/rest/');
  const isUpdatePath = (url) => url.pathname.startsWith('/update/');

  await context.route(isRestPath, async (route) => {
    const req = route.request();
    const url = new URL(req.url());
    const p = url.pathname.replace(/^\/rest/, '');
    const page = framePage(req);
    if (req.method() === 'GET' && p === '/private/users/current' && pendingLoginSync) {
      await pendingLoginSync;
    }
    const result = matchRest(req.method(), p, page, {
      user: currentUser,
      searchParams: url.searchParams,
      body: jsonBody(req),
    });
    if (!result.matched) {
      recordMiss({ kind: 'rest', method: req.method(), path: p, page, scenario, consumer });
      await route.fulfill({
        status: 501,
        contentType: 'application/json',
        body: JSON.stringify({ status: 'ERROR', message: 'error.harness.unmocked', data: null }),
      }).catch(() => {});
      markSettled(req);
      return;
    }
    if (req.method() === 'POST' && p === '/public/auth/login') currentUser = structuredClone(result.data);
    if (req.method() === 'POST' && p === '/public/auth/logout') currentUser = null;
    await route.fulfill({
      status: result.status ?? 200,
      contentType: 'application/json',
      body: JSON.stringify(envelopeFor(result.data)),
    }).catch(() => {});
    markSettled(req);
  });

  // One handler for /update/* (Playwright applies the LAST matching route, so keep it single).
  await context.route(isUpdatePath, async (route) => {
    const req = route.request();
    const url = new URL(req.url());
    const page = framePage(req);
    const result = matchUpdate(req.method(), url.pathname, updateStatus, { body: jsonBody(req) });
    if (!result.matched) {
      recordMiss({ kind: 'update', method: req.method(), path: url.pathname, page, scenario, consumer });
      await route.fulfill({
        status: 501,
        contentType: 'application/json',
        body: JSON.stringify({ error: 'unmocked update endpoint' }),
      }).catch(() => {});
      markSettled(req);
      return;
    }
    await route.fulfill({
      status: result.status,
      contentType: 'application/json',
      body: JSON.stringify(result.data),
    }).catch(() => {});
    markSettled(req);
  });

  const snapshotPagesPending = async (pages) => {
    const pending = [];
    for (const p of pages) {
      if (p.isClosed()) continue;
      for (const f of p.frames()) {
        if (f.isDetached()) continue;
        try {
          const entries = await Promise.race([
            f.evaluate(() => {
              const t = globalThis.__mdmeshHarnessTracker;
              return t ? [...t.pending.values()] : [];
            }),
            new Promise((r) => setTimeout(() => r([]), 250)),
          ]);
          if (Array.isArray(entries)) pending.push(...entries);
        } catch {
          // Page or frame may have closed, navigated, or crashed.
        }
      }
    }
    return pending;
  };

  const pendingPageDrains = new Set();

  const drainInFlight = async (targetPages = null) => {
    if (!targetPages && pendingPageDrains.size > 0) {
      await Promise.allSettled([...pendingPageDrains]);
    }
    const pageSet = targetPages ? new Set(targetPages) : null;
    const activePages = () => (targetPages ?? context.pages());
    const matchingInFlight = () => (
      pageSet
        ? [...inFlight.values()].filter((e) => e.pageObj === null || pageSet.has(e.pageObj))
        : [...inFlight.values()]
    );
    const deadline = Date.now() + IN_FLIGHT_DRAIN_MS;
    let pagePending = await snapshotPagesPending(activePages());
    while (matchingInFlight().length > 0 || pagePending.length > 0) {
      const remaining = deadline - Date.now();
      if (remaining <= 0) break;
      const entries = matchingInFlight();
      if (entries.length > 0) {
        await Promise.race([
          Promise.all(entries.map((e) => e.done)),
          new Promise((r) => setTimeout(r, remaining)),
        ]);
      } else {
        // A page started fetch/XHR before close() and Node has not received its request event yet.
        await waitForRequestOr(Math.min(remaining, 25));
      }
      pagePending = await snapshotPagesPending(activePages());
    }
    // Any API request still unresolved at shutdown that has no explicit fixture is recorded as a miss.
    const missKey = (m) => `${m.kind} ${m.method} ${m.path}`;
    const alreadyRecorded = new Set(contextMisses.map(missKey));
    for (const entry of matchingInFlight()) {
      const matched = entry.kind === 'rest'
        ? matchRest(entry.method, entry.path, entry.page, {
            user: currentUser,
            searchParams: entry.url.searchParams,
            body: entry.body,
          }).matched
        : matchUpdate(entry.method, entry.path, updateStatus, { body: entry.body }).matched;
      if (!matched) {
        const miss = { kind: entry.kind, method: entry.method, path: entry.path, page: entry.page, scenario, consumer };
        recordMiss(miss);
        alreadyRecorded.add(missKey(miss));
      }
      if (pageSet) inFlight.delete(entry.req);
    }
    for (const entry of pagePending) {
      const key = missKey(entry);
      if (alreadyRecorded.has(key)) continue;
      const matched = entry.kind === 'rest'
        ? matchRest(entry.method, entry.path, entry.page, {
            user: currentUser,
            searchParams: new URLSearchParams(entry.search || ''),
            body: null,
          }).matched
        : matchUpdate(entry.method, entry.path, updateStatus, { body: null }).matched;
      if (!matched) {
        recordMiss({ kind: entry.kind, method: entry.method, path: entry.path, page: entry.page, scenario, consumer });
        alreadyRecorded.add(key);
      }
    }
    if (!pageSet) inFlight.clear();
  };

  // Drain each page's in-page tracker before an explicit page.close() tears down its frames.
  const wrappedPages = new WeakSet();
  const wrapPage = (page) => {
    if (!page || wrappedPages.has(page)) return page;
    wrappedPages.add(page);
    const origPageClose = page.close.bind(page);
    let drained = false;
    page.close = async (...args) => {
      if (!drained && !page.isClosed()) {
        drained = true;
        const drain = drainInFlight([page]);
        pendingPageDrains.add(drain);
        try {
          await drain;
        } finally {
          pendingPageDrains.delete(drain);
        }
      }
      return origPageClose(...args);
    };
    return page;
  };
  context.on('page', wrapPage);
  const origNewPage = context.newPage.bind(context);
  context.newPage = async (...args) => wrapPage(await origNewPage(...args));

  const origClose = context.close.bind(context);
  context.close = async (...args) => {
    await drainInFlight();
    await origClose(...args);
    if (!reportedOnClose && contextMisses.length > 0) {
      reportedOnClose = true;
      markReported(contextMisses);
      throw new UnexpectedApiCallsError(contextMisses);
    }
  };
  return context;
}
