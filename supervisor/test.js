const t = require('node:test');
const a = require('node:assert');
const { semverGt, isReleaseVersion, agentOffer, pickRelease, shapeStatus, updateBlocked, blockedLogLine, missedSecurity, imageTags, nextPhase, isTerminal, apkAsset, sha256Matches, recoveryPage, isPublishTemp,
  assetRequest, fetchAsset, envValue, applyLine, applyRefusal, refusal, imagePins, deploymentAdminVerdict,
  legacyDeploymentAdmin, publicStatus } = require('./lib');

// The digest-pinned refs server.js passes apply.sh after the signed manifest verified (components.images).
const PIN = { server: 'ghcr.io/mdmesh-app/mdmesh-server@sha256:' + 'a'.repeat(64),
  web: 'ghcr.io/mdmesh-app/mdmesh-web@sha256:' + 'b'.repeat(64),
  supervisor: 'ghcr.io/mdmesh-app/mdmesh-supervisor@sha256:' + 'c'.repeat(64) };
const applyArgs = (v, pins = PIN) => [v, pins.server, pins.web, pins.supervisor];
// components.platforms of a release with Arm64 images: the tests pass on either kind of host (CI runs them on both).
const PLATFORMS = 'linux/amd64,linux/arm64';

t.test('semverGt', () => {
  a.equal(semverGt('1.2.4', '1.2.3'), true);
  a.equal(semverGt('1.2.3', '1.2.3'), false);
  a.equal(semverGt('v2.0.0', 'v1.9.9'), true);
  a.equal(semverGt('1.0.0', '2.0.0'), false);
  a.equal(semverGt('bad', '1.0.0'), false);
  // Pre-releases order before their release, and among themselves by identifier (semver 2.0 precedence).
  a.equal(semverGt('0.6.0', '0.6.0-rc.1'), true);
  a.equal(semverGt('0.6.0-rc.1', '0.6.0'), false);
  a.equal(semverGt('0.6.0-rc.2', '0.6.0-rc.1'), true);
  a.equal(semverGt('0.6.0-rc.10', '0.6.0-rc.9'), true, 'numeric identifiers compare as numbers');
  a.equal(semverGt('0.6.0-rc.1', '0.6.0-beta.2'), true, 'others as text');
  a.equal(semverGt('0.6.0-rc.1.1', '0.6.0-rc.1'), true, 'more identifiers win when the rest are equal');
  a.equal(semverGt('0.6.0-1', '0.6.0-rc'), false, 'numeric identifiers order before text');
  a.equal(semverGt('0.6.0-rc.1', '0.5.9'), true);
  a.equal(semverGt('0.6.0+build.7', '0.6.0'), false, 'build metadata is ignored');
  a.equal(semverGt('1.2.3abc', '1.0.0'), false, 'not a version');
});

t.test('isReleaseVersion — a version a release can be published as (not 0.0.0, a -dev build or junk)', () => {
  for (const v of ['0.6.0', '1.2.3', '0.6.0-rc.1']) a.equal(isReleaseVersion(v), true, v);
  for (const v of ['0.0.0', '0.6.0-dev', 'latest', '', null, 'v0.6.0', '0.6']) a.equal(isReleaseVersion(v), false, String(v));
});

t.test('agentOffer — the running release\'s agent; the latest\'s only when the running version is unknown', () => {
  const runningDesc = { version: '0.6.0', of: 'running' }, latestDesc = { version: '0.6.1', of: 'latest' };
  a.equal(agentOffer({ kind: 'agent', desc: runningDesc }, latestDesc), runningDesc, 'never the newer one');
  a.equal(agentOffer({ kind: 'unknown', why: 'no such release' }, latestDesc), latestDesc);
  a.equal(agentOffer({ kind: 'unknown', why: 'x' }, null), null);
  a.equal(agentOffer({ kind: 'failed', why: 'signature' }, latestDesc), null, 'a verification failure offers nothing');
  a.equal(agentOffer({ kind: 'transient' }, latestDesc), null, 'not resolved yet: nothing, never the latest');
  a.equal(agentOffer(null, latestDesc), null);
});

t.test('pickRelease — newest stable with a manifest', () => {
  const rs = [
    { tag_name: 'v1.0.0', assets: [{ name: 'manifest.json' }] },
    { tag_name: 'v1.2.0', prerelease: true, assets: [{ name: 'manifest.json' }] },
    { tag_name: 'v1.1.0', assets: [{ name: 'manifest.json' }] },
    { tag_name: 'v1.3.0', assets: [{ name: 'other' }] },
    { tag_name: 'v9.9.9', draft: true, assets: [{ name: 'manifest.json' }] },
  ];
  a.equal(pickRelease(rs, 'stable').tag_name, 'v1.1.0'); // prerelease/no-manifest/draft excluded
  a.equal(pickRelease(rs, 'beta').tag_name, 'v1.2.0');   // prerelease allowed on beta
  a.equal(pickRelease([], 'stable'), null);
});

t.test('shapeStatus', () => {
  a.equal(shapeStatus({ current: '1.0.0', manifest: { version: '1.1.0' }, verified: true }).updateAvailable, true);
  a.equal(shapeStatus({ current: '1.1.0', manifest: { version: '1.1.0' }, verified: true }).updateAvailable, false);
  a.equal(shapeStatus({ current: '1.0.0', manifest: { version: '1.1.0' }, verified: false }).updateAvailable, false);
  a.equal(shapeStatus({ current: '1.0.0', manifest: { version: '1.1.0' }, verified: true }).blocked, null);
  // A newer release this install can't apply (updateBlocked): not offered as an update; the reason is shown instead.
  const blocked = { code: 'platform', reason: 'no images for this host' };
  const st = shapeStatus({ current: '1.0.0', manifest: { version: '1.1.0' }, verified: true, blocked });
  a.equal(st.updateAvailable, false);
  a.equal(st.blocked, 'no images for this host');
  a.equal(st.blockedCode, 'platform');
  a.equal(st.latest, '1.1.0');
  a.equal(shapeStatus({ current: '1.0.0', manifest: { version: '1.1.0' }, verified: true }).blockedCode, null);
});

t.test('shapeStatus — a blocked release leaves its own security fixes missing too', () => {
  const manifest = { version: '0.6.1', securityReleases: ['0.5.1', '0.6.0', '0.6.1'] };
  const blocked = { code: 'owner', reason: 'r' };
  a.deepEqual(shapeStatus({ current: '0.5.1', manifest, verified: true }).missedSecurity, ['0.6.0'], 'offered: its notes say so');
  a.deepEqual(shapeStatus({ current: '0.5.1', manifest, verified: true, blocked }).missedSecurity, ['0.6.0', '0.6.1']);
  a.deepEqual(shapeStatus({ current: '0.6.0', manifest: { version: '0.6.1', securityReleases: ['0.6.0'] }, verified: true, blocked })
    .missedSecurity, [], 'no security release newer than the running one');
});

t.test('blockedLogLine — once per reason', () => {
  const b = { code: 'owner', reason: 'r1' };
  let x = blockedLogLine(null, b);
  a.equal(x.line, '[update] not offered: r1');
  x = blockedLogLine(x.lastReason, b);
  a.equal(x.line, null, 'the next poll finds the same: nothing logged');
  x = blockedLogLine(x.lastReason, { code: 'platform', reason: 'r2' });
  a.equal(x.line, '[update] not offered: r2', 'another reason');
  x = blockedLogLine(x.lastReason, null);
  a.deepEqual(x, { line: null, lastReason: null }, 'installable again');
  a.equal(blockedLogLine(x.lastReason, { code: 'platform', reason: 'r2' }).line, '[update] not offered: r2', 'blocked again: logged again');
});

t.test('updateBlocked — why a newer verified release can\'t be applied by this supervisor, or null', () => {
  const m = (v, platforms = PLATFORMS) => ({ version: v, components: { images: PIN, platforms } });
  const args = { current: '0.6.0', verified: true, imageOwner: 'mdmesh-app', platform: 'linux/arm64', applySupported: true };
  a.equal(updateBlocked({ ...args, manifest: m('0.6.1') }), null);
  a.deepEqual(updateBlocked({ ...args, manifest: m('0.6.1', 'linux/amd64') }), { code: 'platform',
    reason: 'the signed release 0.6.1 has no images for this host (linux/arm64), only for linux/amd64, so it cannot be applied' });
  const owner = updateBlocked({ ...args, manifest: m('0.6.1'), imageOwner: 'forkco' });
  a.equal(owner.code, 'owner');
  a.match(owner.reason, /this install pulls ghcr\.io\/forkco/);
  const tags = updateBlocked({ ...args, manifest: { version: '0.6.1' } });
  a.equal(tags.code, 'digests');
  a.match(tags.reason, /names its images by tag only/);
  a.equal(updateBlocked({ ...args, manifest: { version: '0.6.1', components: { images: { ...PIN, web: 'x' } } } }).code, 'digests');
  // Only a newer, verified release on an install that applies updates itself can be blocked.
  a.equal(updateBlocked({ ...args, manifest: m('0.6.0', 'linux/amd64') }), null, 'the running version');
  a.equal(updateBlocked({ ...args, manifest: m('0.5.1', 'linux/amd64') }), null, 'an older one');
  a.equal(updateBlocked({ ...args, manifest: m('0.6.1', 'linux/amd64'), verified: false }), null, 'unverified');
  a.equal(updateBlocked({ ...args, manifest: null }), null);
  a.equal(updateBlocked({ ...args, manifest: m('0.6.1', 'linux/amd64'), applySupported: false }), null,
    'a native install builds from source: the images are not its concern');
});

t.test('missedSecurity — the security releases an update skips over', () => {
  const m = (version, securityReleases) => ({ version, securityReleases });
  // Boundaries: the running version and the offered one are both left out; only what lies strictly between counts.
  a.deepEqual(missedSecurity(m('0.1.15', ['0.1.12', '0.1.13', '0.1.15']), true, '0.1.12'), ['0.1.13']);
  a.deepEqual(missedSecurity(m('0.1.15', ['0.1.11']), true, '0.1.12'), []);           // older than current: has it
  a.deepEqual(missedSecurity(m('0.1.15', ['0.1.16']), true, '0.1.12'), []);           // newer than the offer
  // Several, oldest first, whatever the manifest's order; duplicates once.
  a.deepEqual(missedSecurity(m('0.5.2', ['0.5.1', '0.4.2', '0.3.8', '0.4.2']), true, '0.4.0'), ['0.4.2', '0.5.1']);
  a.deepEqual(missedSecurity(m('0.1.15', ['0.1.12', '0.1.13', '0.1.14']), true, '0.1.11'), ['0.1.12', '0.1.13', '0.1.14']);
  // None missed: no security release in between, or already on the latest.
  a.deepEqual(missedSecurity(m('0.1.15', ['0.1.10']), true, '0.1.14'), []);
  a.deepEqual(missedSecurity(m('0.1.15', ['0.1.13']), true, '0.1.15'), []);
  a.deepEqual(missedSecurity(m('0.1.15', []), true, '0.1.12'), []);
  // The offered release is itself a security release: its notes say so; nothing missed.
  a.deepEqual(missedSecurity(m('0.1.13', ['0.1.13']), true, '0.1.12'), []);
  // A manifest from before the field (0.4.x release tooling), or with something else in it.
  a.deepEqual(missedSecurity({ version: '0.5.2' }, true, '0.4.0'), []);
  a.deepEqual(missedSecurity(m('0.5.2', '0.5.1'), true, '0.4.0'), []);
  a.deepEqual(missedSecurity(m('0.5.2', [1, null, '0.5.1-beta.1', 'v0.5.1', '0.5.1']), true, '0.4.0'), ['0.5.1']);
  // Only a verified manifest is trusted.
  a.deepEqual(missedSecurity(m('0.1.15', ['0.1.13']), false, '0.1.12'), []);
  a.deepEqual(missedSecurity(null, true, '0.1.12'), []);
  // A running version that isn't X.Y.Z can't be compared.
  a.deepEqual(missedSecurity(m('0.1.15', ['0.1.13']), true, 'dev'), []);
});

t.test('shapeStatus — missedSecurity', () => {
  const manifest = { version: '0.1.15', securityReleases: ['0.1.13', '0.1.15'] };
  a.deepEqual(shapeStatus({ current: '0.1.12', manifest, verified: true }).missedSecurity, ['0.1.13']);
  a.deepEqual(shapeStatus({ current: '0.1.12', manifest, verified: false }).missedSecurity, []);
  a.deepEqual(shapeStatus({ current: '0.1.12', manifest: { version: '0.1.15' }, verified: true }).missedSecurity, []);
  a.deepEqual(shapeStatus({ current: '0.1.12', manifest: null, verified: false }).missedSecurity, []);
});

t.test('imageTags', () => {
  const m = { version: '1.1.0', components: { serverImage: 'ghcr.io/o/mdmesh-server:1.1.0', webImage: 'ghcr.io/o/mdmesh-web:1.1.0' } };
  a.deepEqual(imageTags(m), { serverImage: 'ghcr.io/o/mdmesh-server:1.1.0', webImage: 'ghcr.io/o/mdmesh-web:1.1.0', version: '1.1.0' });
  a.deepEqual(imageTags(null), { serverImage: null, webImage: null, version: null });
});

t.test('apkAsset', () => {
  const manifest = { version: '1.2.0', components: { apk: { file: 'mdmesh-agent.apk', versionCode: 120, sha256: 'abc', signatureChecksum: 'x' } } };
  const release = { assets: [{ name: 'mdmesh-agent.apk', browser_download_url: 'https://gh/dl/mdmesh-agent.apk',
    url: 'https://api.gh/repos/o/r/releases/assets/7' }, { name: 'manifest.json' }] };
  // Both URLs are kept: a private repo only serves the bytes through the asset API URL (see assetRequest).
  a.deepEqual(apkAsset(release, manifest), { version: '1.2.0', versionCode: 120, sha256: 'abc', url: 'https://gh/dl/mdmesh-agent.apk',
    apiUrl: 'https://api.gh/repos/o/r/releases/assets/7' });
  const noApi = { assets: [{ name: 'mdmesh-agent.apk', browser_download_url: 'https://gh/dl/mdmesh-agent.apk' }] };
  a.equal(apkAsset(noApi, manifest).apiUrl, null);
  a.equal(apkAsset({ assets: [] }, manifest), null);     // asset not present
  a.equal(apkAsset(release, { version: '1.2.0', components: {} }), null); // no apk block
  a.equal(apkAsset(null, null), null);
});

// A private repo 404s browser_download_url even with a token; only the asset API URL + octet-stream + token serves
// the bytes (seen in a live update against a private repo).
t.test('assetRequest — token: asset API URL with octet-stream + Bearer; no token: browser_download_url, no auth', () => {
  const asset = { url: 'https://api.github.com/repos/o/r/releases/assets/1', browser_download_url: 'https://github.com/o/r/releases/download/v1/m.json' };
  a.deepEqual(assetRequest(asset, 'tok'), { url: asset.url,
    headers: { 'User-Agent': 'mdmesh-updater', Accept: 'application/octet-stream', Authorization: 'Bearer tok' } });
  a.deepEqual(assetRequest(asset, ''), { url: asset.browser_download_url, headers: { 'User-Agent': 'mdmesh-updater' } });
  // No API URL known (an older cached shape): the browser URL, and the token is never sent to it.
  a.deepEqual(assetRequest({ browser_download_url: asset.browser_download_url }, 'tok'),
    { url: asset.browser_download_url, headers: { 'User-Agent': 'mdmesh-updater' } });
});

t.test('assetRequest — the token goes only to an https://api.github.com asset URL; anything else gets the browser URL, no token', () => {
  const bdu = 'https://github.com/o/r/releases/download/v1/m.json';
  for (const url of ['https://evil.example/repos/o/r/releases/assets/1', 'http://api.github.com/repos/o/r/releases/assets/1',
    'https://api.github.com.evil.example/x', 'https://user@evil.example/x', 'not a url']) {
    a.deepEqual(assetRequest({ url, browser_download_url: bdu }, 'tok'), { url: bdu, headers: { 'User-Agent': 'mdmesh-updater' } }, url);
  }
  a.equal(assetRequest({ url: 'https://api.github.com:443/repos/o/r/releases/assets/1', browser_download_url: bdu }, 'tok').headers.Authorization,
    'Bearer tok');
});

t.test('fetchAsset — refuses a non-https URL: the first one and every redirect hop', async () => {
  const plain = mockFetch({ 'http://github.com/dl/m.json': { status: 200, body: 'X' } });
  await a.rejects(fetchAsset({ browser_download_url: 'http://github.com/dl/m.json' }, '', plain), /https/);
  a.equal(plain.calls.length, 0, 'nothing is fetched over http');
  const hop = mockFetch({
    'https://api.github.com/repos/o/r/releases/assets/1': { status: 302, location: 'http://cdn.example/x' },
    'http://cdn.example/x': { status: 200, body: 'X' },
  });
  await a.rejects(fetchAsset({ url: 'https://api.github.com/repos/o/r/releases/assets/1' }, 'tok', hop), /https/);
  a.deepEqual(hop.calls.map((c) => c.url), ['https://api.github.com/repos/o/r/releases/assets/1'], 'the http hop is never requested');
});

t.test('fetchAsset — cancels each redirect response body before following it (no dangling sockets)', async () => {
  let cancelled = 0;
  const redirect = { status: 302, headers: new Headers({ location: 'https://cdn.test/x' }), body: { cancel: async () => { cancelled++; } } };
  const final = new Response('X', { status: 200 });
  const f = async (url) => (url === 'https://api.github.com/repos/o/r/releases/assets/1' ? redirect : final);
  const r = await fetchAsset({ url: 'https://api.github.com/repos/o/r/releases/assets/1' }, 'tok', f);
  a.equal(await r.text(), 'X');
  a.equal(cancelled, 1);
  // A redirect without a body (body: null) is fine too.
  const f2 = async (url) => (url === 'https://api.github.com/a' ? { status: 302, headers: new Headers({ location: '/b' }), body: null } : final);
  a.equal((await fetchAsset({ url: 'https://api.github.com/a' }, 'tok', f2)).status, 200);
});

/** A scripted fetch: `routes` maps URL → { status, location?, body? }; every call is recorded with its headers. */
function mockFetch(routes) {
  const calls = [];
  const fn = async (url, opts) => {
    calls.push({ url: String(url), headers: { ...(opts && opts.headers) }, redirect: opts && opts.redirect });
    const r = routes[String(url)];
    if (!r) return new Response('nope', { status: 404 });
    return new Response(r.body == null ? null : r.body, { status: r.status || 200, headers: r.location ? { location: r.location } : {} });
  };
  fn.calls = calls;
  return fn;
}

t.test('fetchAsset — follows the API 302 to the CDN and never sends the token to another origin', async () => {
  const asset = { url: 'https://api.github.com/repos/o/r/releases/assets/1', browser_download_url: 'https://github.com/dl/m.json' };
  const f = mockFetch({
    [asset.url]: { status: 302, location: 'https://objects.githubusercontent.com/signed?sig=x' },
    'https://objects.githubusercontent.com/signed?sig=x': { status: 200, body: 'BYTES' },
  });
  const r = await fetchAsset(asset, 'tok', f);
  a.equal(r.status, 200);
  a.equal(await r.text(), 'BYTES');
  a.equal(f.calls.length, 2);
  a.equal(f.calls[0].headers.Authorization, 'Bearer tok');
  a.equal(f.calls[0].headers.Accept, 'application/octet-stream');
  a.equal(f.calls[1].headers.Authorization, undefined, 'the token must not reach the CDN host');
  a.ok(f.calls.every((c) => c.redirect === 'manual'), 'redirects are followed by hand, not by fetch');
});

t.test('fetchAsset — same-origin redirect keeps the token; once dropped it stays dropped; relative Location resolves', async () => {
  const f = mockFetch({
    'https://api.github.com/a': { status: 301, location: '/b' },
    'https://api.github.com/b': { status: 302, location: 'https://cdn.example/c' },
    'https://cdn.example/c': { status: 307, location: 'https://api.github.com/d' },
    'https://api.github.com/d': { status: 200, body: 'D' },
  });
  const r = await fetchAsset({ url: 'https://api.github.com/a' }, 'tok', f);
  a.equal(await r.text(), 'D');
  a.deepEqual(f.calls.map((c) => [c.url, c.headers.Authorization || null]), [
    ['https://api.github.com/a', 'Bearer tok'],
    ['https://api.github.com/b', 'Bearer tok'],
    ['https://cdn.example/c', null],
    ['https://api.github.com/d', null],
  ]);
});

t.test('fetchAsset — no token: browser_download_url; non-redirect errors are returned; redirect loops are cut off', async () => {
  const f = mockFetch({ 'https://github.com/dl/m.json': { status: 404 } });
  const r = await fetchAsset({ url: 'https://api.github.com/x', browser_download_url: 'https://github.com/dl/m.json' }, '', f);
  a.equal(r.status, 404);
  a.equal(f.calls[0].url, 'https://github.com/dl/m.json');
  a.equal(f.calls[0].headers.Authorization, undefined);
  const loop = mockFetch({ 'https://h/a': { status: 302, location: 'https://h/a' } });
  await a.rejects(fetchAsset({ browser_download_url: 'https://h/a' }, '', loop), /too many redirects/);
  a.equal(loop.calls.length, 6);
  await a.rejects(fetchAsset({}, 'tok', mockFetch({})), /no download URL/);
});

t.test('fetchAsset — a 618 (the CDN refused its signed URL) is tried once more from the first URL, which signs a new one', async () => {
  const bdu = 'https://github.com/dl/m.json';
  const script = (refusals) => {
    const f = async (url) => {
      f.urls.push(url);
      if (url === bdu) return new Response(null, { status: 302, headers: { location: 'https://cdn.example/s' + f.urls.length } });
      return refusals-- > 0 ? { status: 618, ok: false, headers: new Headers(), body: null } : new Response('BYTES');
    };
    f.urls = [];
    return f;
  };
  const once = script(1);
  a.equal(await (await fetchAsset({ browser_download_url: bdu }, '', once)).text(), 'BYTES');
  a.deepEqual(once.urls, [bdu, 'https://cdn.example/s1', bdu, 'https://cdn.example/s3']);
  const twice = script(2);
  a.equal((await fetchAsset({ browser_download_url: bdu }, '', twice)).status, 618, 'only once');
  a.equal(twice.urls.length, 4);
});

t.test('envValue — reads KEY=value from .env text as compose does (the last match), tolerating quotes/CRLF', () => {
  const env = 'A=1\nCURRENT_VERSION=0.0.2\nCURRENT_VERSION=9.9.9\n# CURRENT_VERSION=bad\n';
  a.equal(envValue(env, 'CURRENT_VERSION'), '9.9.9');
  a.equal(envValue('CURRENT_VERSION="0.3.1"\r\n', 'CURRENT_VERSION'), '0.3.1');
  a.equal(envValue("CURRENT_VERSION='0.3.1'  \n", 'CURRENT_VERSION'), '0.3.1');
  a.equal(envValue('XCURRENT_VERSION=1\n', 'CURRENT_VERSION'), null);
  a.equal(envValue('CURRENT_VERSION=\n', 'CURRENT_VERSION'), null);  // empty = unset
  a.equal(envValue('', 'CURRENT_VERSION'), null);
  a.equal(envValue(null, 'CURRENT_VERSION'), null);
});

t.test('imagePins — the three digest-pinned refs, under the owner this install pulls from, or why not', () => {
  const m = (images, version = '0.5.0') => ({ version,
    components: { serverImage: 'ghcr.io/mdmesh-app/mdmesh-server:' + version, images, platforms: PLATFORMS } });
  a.deepEqual(imagePins(m(PIN), 'mdmesh-app'), PIN);
  a.deepEqual(imagePins(m(PIN), null), PIN, 'no IMAGE_OWNER in .env: compose\'s default owner');
  // A release from tooling before digest pinning (tags only): refused, saying so.
  a.match(imagePins(m(undefined), 'mdmesh-app').error, /^the signed release 0\.5\.0 names its images by tag only, without digests/);
  a.match(imagePins({ version: '0.5.0' }, 'mdmesh-app').error, /by tag only/);
  a.match(imagePins(m([PIN.server]), 'mdmesh-app').error, /by tag only/);
  // Each ref must be repo@sha256:<64 lowercase hex>.
  for (const bad of ['ghcr.io/mdmesh-app/mdmesh-web:0.5.0', 'ghcr.io/mdmesh-app/mdmesh-web@sha256:' + 'B'.repeat(64),
    'ghcr.io/mdmesh-app/mdmesh-web@sha256:' + 'b'.repeat(63), 'mdmesh-web@sha256:' + 'b'.repeat(64), 7, null]) {
    a.equal(imagePins(m({ ...PIN, web: bad }), 'mdmesh-app').error,
      'the signed release 0.5.0 has no valid digest for its web image, so it cannot be applied', String(bad));
  }
  // A fork's install (its own IMAGE_OWNER) following upstream releases, or upstream images in a fork's manifest.
  a.equal(imagePins(m(PIN), 'forkco').error, 'the signed release 0.5.0 pins its server image at ghcr.io/mdmesh-app/mdmesh-server, '
    + 'but this install pulls ghcr.io/forkco/mdmesh-server (IMAGE_OWNER=forkco in .env). Set GITHUB_REPO to the repository '
    + 'that publishes forkco\'s images, or IMAGE_OWNER to the owner this release names, then run docker compose up -d');
  a.match(imagePins(m({ ...PIN, supervisor: 'ghcr.io/other/mdmesh-supervisor@sha256:' + 'c'.repeat(64) }), 'mdmesh-app').error,
    /pins its supervisor image at ghcr\.io\/other\/mdmesh-supervisor/);
  a.match(imagePins(m({ ...PIN, web: 'ghcr.io/mdmesh-app/mdmesh-server@sha256:' + 'b'.repeat(64) }), 'mdmesh-app').error,
    /pins its web image at ghcr\.io\/mdmesh-app\/mdmesh-server/, 'each image must be its own repository');
});

t.test('imagePins — the release has images for this host\'s platform (components.platforms)', () => {
  const m = (platforms) => ({ version: '0.6.0', components: { images: PIN, ...(platforms === undefined ? {} : { platforms }) } });
  a.deepEqual(imagePins(m(PLATFORMS), 'mdmesh-app', 'linux/amd64'), PIN);
  a.deepEqual(imagePins(m(PLATFORMS), 'mdmesh-app', 'linux/arm64'), PIN);
  // A manifest from before Arm64 images has no platforms: linux/amd64 only.
  a.deepEqual(imagePins(m(undefined), 'mdmesh-app', 'linux/amd64'), PIN);
  a.equal(imagePins(m(undefined), 'mdmesh-app', 'linux/arm64').error,
    'the signed release 0.6.0 has no images for this host (linux/arm64), only for linux/amd64, so it cannot be applied');
  a.match(imagePins(m('linux/amd64'), 'mdmesh-app', 'linux/arm64').error, /no images for this host \(linux\/arm64\)/);
  a.match(imagePins(m(PLATFORMS), 'mdmesh-app', 'linux/arm').error, /no images for this host \(linux\/arm\)/, 'a whole name, not a prefix');
  for (const bad of [['linux/amd64'], 7, null, '']) {
    a.match(imagePins(m(bad), 'mdmesh-app', 'linux/amd64').error, /no images for this host/, String(bad));
  }
  // Without a platform argument: the one this supervisor runs on (docker pulled it from the same kind of index).
  a.deepEqual(imagePins(m(PLATFORMS), 'mdmesh-app'), PIN);
});

t.test('applyRefusal — the Update guard says what is actually true', () => {
  const m = (v) => ({ version: v, components: { images: PIN, platforms: PLATFORMS } });
  a.equal(applyRefusal({ manifest: m('0.0.3'), current: '0.0.2', skipVersion: null }), null, 'a newer verified release applies');
  a.equal(applyRefusal({ manifest: m('0.0.3'), current: '0.0.2', skipVersion: '0.0.3' }), null, 'the auto skip never blocks a manual Update');
  a.equal(applyRefusal({ manifest: null, current: '0.0.2' }), 'no verified update available');
  a.equal(applyRefusal({ manifest: {}, current: '0.0.2' }), 'the verified manifest has no version');
  // The semverGt guard: never re-apply the running (or an older) version: it would overwrite /backups/latest.
  a.equal(applyRefusal({ manifest: m('0.0.4'), current: '0.0.4', skipVersion: null }), 'already running 0.0.4');
  a.equal(applyRefusal({ manifest: m('0.0.3'), current: '0.0.4', skipVersion: null }), 'already running 0.0.4 (newer than 0.0.3)');
  a.equal(applyRefusal({ manifest: m('0.0.4'), current: '0.0.4', skipVersion: '0.0.4' }),
    'already running 0.0.4, whose update failed: if it is not healthy, use Roll back (/recovery) to return to the previous version');
  // A non-release manifest version (not X.Y.Z) is refused for what it is, not as "already running".
  a.equal(applyRefusal({ manifest: m('nightly'), current: '0.0.4', skipVersion: null }),
    'the verified release version "nightly" is not a release version (X.Y.Z), so it cannot be applied');
  a.equal(applyRefusal({ manifest: m('nightly'), current: 'latest', skipVersion: null }),
    'the verified release version "nightly" is not a release version (X.Y.Z), so it cannot be applied');
  a.equal(applyRefusal({ manifest: m('0.0.4'), current: 'latest', skipVersion: null }),
    'the running version "latest" is not a release version (X.Y.Z), so it cannot be compared: update by hand');
  // A newer release must pin its images by digest under this install's owner (imagePins); the version checks come first.
  a.match(applyRefusal({ manifest: { version: '0.0.5' }, current: '0.0.4' }), /names its images by tag only/);
  a.match(applyRefusal({ manifest: m('0.0.5'), current: '0.0.4', imageOwner: 'forkco' }), /this install pulls ghcr\.io\/forkco/);
  a.equal(applyRefusal({ manifest: m('0.0.5'), current: '0.0.4', imageOwner: 'mdmesh-app' }), null);
  a.equal(applyRefusal({ manifest: { version: '0.0.4' }, current: '0.0.4' }), 'already running 0.0.4');
  // ... and have images for this host's platform.
  const amd64Only = { version: '0.0.5', components: { images: PIN, platforms: 'linux/amd64' } };
  a.match(applyRefusal({ manifest: amd64Only, current: '0.0.4', platform: 'linux/arm64' }), /no images for this host \(linux\/arm64\)/);
  a.equal(applyRefusal({ manifest: amd64Only, current: '0.0.4', platform: 'linux/amd64' }), null);
});

t.test('sha256Matches — the APK publish gate', () => {
  const buf = Buffer.from('hello');
  const sha = require('crypto').createHash('sha256').update(buf).digest('hex');
  a.equal(sha256Matches(buf, sha), true);
  a.equal(sha256Matches(buf, sha.toUpperCase()), true);   // case-insensitive
  a.equal(sha256Matches(buf, 'deadbeef'), false);         // mismatch → refuse
  a.equal(sha256Matches(buf, ''), false);                 // missing → refuse
  a.equal(sha256Matches(Buffer.from('hellö'), sha), false);
});

t.test('apply phase state machine', () => {
  a.equal(nextPhase('authorizing'), 'backup');
  a.equal(nextPhase('backup'), 'pull');
  a.equal(nextPhase('healthcheck'), 'done');
  a.equal(nextPhase('done'), null);     // end of happy path
  a.equal(nextPhase('rollback'), null); // not on the happy path
  a.equal(isTerminal('done'), true);
  a.equal(isTerminal('rolled_back'), true);
  a.equal(isTerminal('failed'), true);
  a.equal(isTerminal('pull'), false);
  a.equal(isTerminal('rollback'), false);
});

t.test('applyLine — PHASE sets the phase; every ERR line is kept (the first cause and the recovery steps both show)', () => {
  let ap = { phase: 'authorizing', error: null };
  ap = applyLine(ap, 'PHASE healthcheck');
  a.equal(ap.phase, 'healthcheck');
  ap = applyLine(ap, 'ERR health check failed after 180s');
  ap = applyLine(ap, 'PHASE rollback');
  ap = applyLine(ap, 'ERR database restore failed: ERROR: boom');
  a.equal(ap.phase, 'rollback');
  a.equal(ap.error, 'health check failed after 180s | database restore failed: ERROR: boom');
  a.equal(applyLine(ap, 'Container x Started'), ap, 'other lines leave the view alone');
  // A terminal phase is published by the close handler, together with the new `current`, never straight from the
  // script's line: a client that stops polling at `done`/`rolled_back` must not read the old version.
  for (const p of ['done', 'rolled_back', 'failed']) a.equal(applyLine(ap, 'PHASE ' + p).phase, 'rollback', p);
  a.equal(applyLine(ap, 'OK 1.2.3'), ap);
});

t.test('recoveryPage — marks the page with whether apply/rollback is supported', () => {
  const html = require('fs').readFileSync(require('path').join(__dirname, 'recovery.html'), 'utf8');
  a.equal(html.split('<body>').length, 2, 'recovery.html must have exactly one bare <body> tag to mark');
  const off = recoveryPage(html, false), on = recoveryPage(html, true);
  a.ok(off.includes('<body data-apply="0">'));
  a.ok(on.includes('<body data-apply="1">'));
  a.ok(!off.includes('<body>') && !on.includes('<body>'));
  // The page itself hides the Roll back card and shows the manual steps under data-apply="0" (CSS, no JS needed).
  a.match(html, /body\[data-apply="0"\] #rbcard\{display:none\}/);
  a.match(html, /body:not\(\[data-apply="0"\]\) #manual\{display:none\}/);
  a.ok(html.includes('./setup.sh --update<') && html.includes('sudo ./setup.sh --update --native'));
});

t.test('recovery.html escapes status strings before they reach innerHTML', () => {
  const html = require('fs').readFileSync(require('path').join(__dirname, 'recovery.html'), 'utf8');
  const m = html.match(/^function esc\(x\)\{.*\}$/m);
  a.ok(m, 'recovery.html defines a one-line function esc(x){…}');
  const esc = new Function(m[0] + '; return esc;')();
  a.equal(esc('<img src=x onerror="a()">&\''), '&lt;img src=x onerror=&quot;a()&quot;&gt;&amp;&#39;');
  a.equal(esc(null), '');
  a.equal(esc(42), '42');
  // Every server/network-derived string concatenated into markup goes through esc() (or v(), which wraps it).
  a.match(html, /function v\(x\)\{return x==null\?'—':esc\(x\)\}/);
  for (const raw of ["'+s.error+'", "'+a.error+'", '(PH[a.phase]||a.phase)', "(a.fromVersion||'?')", "' → '+a.toVersion",
                     "'+(b.error||", "'+e+'"]) {
    a.ok(!html.includes(raw), 'unescaped interpolation left in recovery.html: ' + raw);
  }
});

t.test('isPublishTemp — only publishApk\'s own temp names', () => {
  a.equal(isPublishTemp('agent.apk.0123456789abcdef.tmp', 'agent.apk'), true);
  a.equal(isPublishTemp('agent.apk.0123456789ABCDEF.tmp', 'agent.apk'), false); // randomBytes().toString('hex') is lowercase
  a.equal(isPublishTemp('agent.apk.tmp', 'agent.apk'), false);
  a.equal(isPublishTemp('agent.apk.0123456789abcde.tmp', 'agent.apk'), false);  // 15 hex
  a.equal(isPublishTemp('agent.apk.0123456789abcdef0.tmp', 'agent.apk'), false); // 17 hex
  a.equal(isPublishTemp('agent.apk.0123456789abcdef.tmp.x', 'agent.apk'), false);
  a.equal(isPublishTemp('other.apk.0123456789abcdef.tmp', 'agent.apk'), false);
  a.equal(isPublishTemp('agentXapk.0123456789abcdef.tmp', 'agent.apk'), false);  // the '.' in the name is literal
  a.equal(isPublishTemp('agent.apk.backup', 'agent.apk'), false);
  a.equal(isPublishTemp('a+b(1).apk.0123456789abcdef.tmp', 'a+b(1).apk'), true);  // regex metacharacters in the name
});

// --- Process-level: the real server.js against a local fake GitHub (no network). Skipped without minisign; the
// supervisor image (where CI runs this file) ships it. ---
const cp = require('child_process');
const HAS_MINISIGN = cp.spawnSync('minisign', ['-v']).status === 0;

// publishApk's temp files (PUBLISH_APK_TO.<16 hex>.tmp) sit in Tomcat's public files/ dir; one left by a process that
// died mid-copy would be served under /files/. The supervisor removes them when it starts (and before each publish,
// below): only that exact shape, only a regular file or a link (the link itself, never its target).
t.test('stale publish temp files are removed at start; nothing else in the files dir is touched', { timeout: 20000 }, async (tt) => {
  const fs = require('fs'), os = require('os'), path = require('path'), http = require('http');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'sup-tmp-'));
  let child = null;
  tt.after(async () => {
    if (child && child.exitCode === null && child.signalCode === null) {
      const exited = new Promise((r) => child.once('exit', r));
      child.kill();
      await exited;
    }
    fs.rmSync(dir, { recursive: true, force: true });
  });
  const files = path.join(dir, 'files'), outside = path.join(dir, 'outside');
  fs.mkdirSync(files);
  fs.writeFileSync(outside, 'OUTSIDE');
  fs.writeFileSync(path.join(files, 'agent.apk'), 'CURRENT APK');
  fs.writeFileSync(path.join(files, 'agent.apk.0123456789abcdef.tmp'), 'PARTIAL COPY');     // stale: removed
  fs.symlinkSync(outside, path.join(files, 'agent.apk.fedcba9876543210.tmp'));              // stale link: unlinked, target kept
  fs.mkdirSync(path.join(files, 'agent.apk.aaaaaaaaaaaaaaaa.tmp'));                         // a directory: left alone
  for (const keep of ['agent.apk.tmp', 'agent.apk.backup', 'agent.apk.0123.tmp', 'other.apk.0123456789abcdef.tmp']) {
    fs.writeFileSync(path.join(files, keep), 'KEEP');
  }
  const port = await new Promise((r) => { const s = http.createServer().listen(0, '127.0.0.1', () => { const p = s.address().port; s.close(() => r(p)); }); });
  child = cp.spawn(process.execPath, [path.join(__dirname, 'server.js')], {
    stdio: ['ignore', 'pipe', 'pipe'],
    // No GITHUB_REPO: the startup poll does nothing, so nothing is published and only the start-up cleanup can act.
    env: { ...process.env, GITHUB_REPO: '', GITHUB_TOKEN: '', SUPERVISOR_PORT: String(port), SUPERVISOR_BIND: '127.0.0.1',
      APPLY_SUPPORTED: '0', AUTO_UPDATE: '0', MANIFEST_PUBKEY: path.join(dir, 'none.pub'), APK_CACHE_DIR: path.join(dir, 'apk'),
      PUBLISH_APK_TO: path.join(files, 'agent.apk'), AUTO_FILE: path.join(dir, 'auto.json'),
      RECOVERY_TOKEN_FILE: path.join(dir, 'recovery.token') } });
  let log = '';
  await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('supervisor never listened:\n' + log)), 10000);
    const onExit = (code) => { clearTimeout(timer); reject(new Error(`supervisor exited (${code}):\n${log}`)); };
    const onData = (d) => { log += d; if (log.includes('supervisor on')) { clearTimeout(timer); child.off('exit', onExit); resolve(); } };
    child.stdout.on('data', onData);
    child.stderr.on('data', onData);
    child.on('exit', onExit);
  });
  a.deepEqual(fs.readdirSync(files).sort(), ['agent.apk', 'agent.apk.0123.tmp', 'agent.apk.aaaaaaaaaaaaaaaa.tmp', 'agent.apk.backup',
    'agent.apk.tmp', 'other.apk.0123456789abcdef.tmp'], 'only the stale temp file and link are gone');
  a.equal(fs.readFileSync(outside, 'utf8'), 'OUTSIDE', 'the stale link\'s target is untouched');
  a.equal(fs.readFileSync(path.join(files, 'agent.apk'), 'utf8'), 'CURRENT APK');
});

t.test('/update/status reports the mirrored APK as available once the warm-up download lands, without re-polling; '
  + 'the published copy never goes through a link planted at a temp name, and stale publish temps are removed first',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async (tt) => {
    const fs = require('fs'), os = require('os'), path = require('path'), http = require('http'), crypto = require('crypto');
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'sup-apk-'));
    let gh = null, child = null;
    // One hook, in order: the supervisor and the fake GitHub are fully down before the temp dir they use is removed.
    tt.after(async () => {
      if (child && child.exitCode === null && child.signalCode === null) {
        const exited = new Promise((r) => child.once('exit', r));
        child.kill();
        await exited;
      }
      if (gh) { gh.closeAllConnections(); await new Promise((r) => gh.close(r)); }
      fs.rmSync(dir, { recursive: true, force: true });
    });

    // A signed release: throwaway key pair, a manifest naming the APK by sha256, the detached signature beside it.
    const apk = crypto.randomBytes(4096);
    const manifest = { version: '9.9.9', channel: 'stable', components: { apk: {
      file: 'mdmesh-agent.apk', versionCode: 999, sha256: crypto.createHash('sha256').update(apk).digest('hex') } } };
    fs.writeFileSync(path.join(dir, 'manifest.json'), JSON.stringify(manifest));
    cp.execFileSync('minisign', ['-G', '-W', '-p', path.join(dir, 'k.pub'), '-s', path.join(dir, 'k.key')], { stdio: 'ignore' });
    cp.execFileSync('minisign', ['-S', '-s', path.join(dir, 'k.key'), '-m', path.join(dir, 'manifest.json')], { stdio: 'ignore' });

    // Fake GitHub: the releases API (counted) and the three release assets.
    let releaseCalls = 0;
    gh = http.createServer((req, res) => {
      const base = `http://127.0.0.1:${gh.address().port}`;
      if (req.url.startsWith('/repos/o/r/releases')) {
        releaseCalls++;
        res.setHeader('content-type', 'application/json');
        res.end(JSON.stringify([{ tag_name: 'v9.9.9', html_url: base + '/rel', assets: ['manifest.json', 'manifest.json.minisig', 'mdmesh-agent.apk']
          .map((name) => ({ name, browser_download_url: `https://github.com/dl/${name}` })) }]));
      } else if (req.url === '/dl/mdmesh-agent.apk') {
        // A stale publish temp that appears after start-up (not seen by the start-up cleanup): the publish removes it.
        fs.writeFileSync(path.join(dir, 'files', 'agent.apk.1111111111111111.tmp'), 'STALE');
        res.end(apk);
      }
      else if (req.url === '/dl/manifest.json' || req.url === '/dl/manifest.json.minisig') res.end(fs.readFileSync(path.join(dir, req.url.slice(4))));
      else { res.statusCode = 404; res.end(); }
    });
    await new Promise((r) => gh.listen(0, '127.0.0.1', r));

    // server.js calls the fixed https://api.github.com origin and the https release URLs; a preload maps both to the fake.
    const preload = writePreload(dir);
    // On a native install PUBLISH_APK_TO is in Tomcat's files/ directory, and older versions ran the supervisor as root
    // there. A link planted at the predictable temp name the publish step used to write through must be left alone,
    // target included.
    const files = path.join(dir, 'files'), outside = path.join(dir, 'outside');
    fs.mkdirSync(files);
    fs.writeFileSync(outside, 'NOT AN APK');
    fs.symlinkSync(outside, path.join(files, 'agent.apk.tmp'));
    const port = await new Promise((r) => { const s = http.createServer().listen(0, '127.0.0.1', () => { const p = s.address().port; s.close(() => r(p)); }); });
    child = cp.spawn(process.execPath, ['--require', preload, path.join(__dirname, 'server.js')], {
      stdio: ['ignore', 'pipe', 'pipe'],
      env: { ...process.env, FAKE_ORIGINS: JSON.stringify({ 'https://api.github.com': `http://127.0.0.1:${gh.address().port}`,
        'https://github.com': `http://127.0.0.1:${gh.address().port}` }), GITHUB_REPO: 'o/r', GITHUB_TOKEN: '',
        SUPERVISOR_PORT: String(port), SUPERVISOR_BIND: '127.0.0.1', CURRENT_VERSION: '9.9.9', APPLY_SUPPORTED: '0', AUTO_UPDATE: '0',
        UPDATE_CHANNEL: 'stable', POLL_INTERVAL_HOURS: '6',
        MANIFEST_PUBKEY: path.join(dir, 'k.pub'), APK_CACHE_DIR: path.join(dir, 'apk'), PUBLISH_APK_TO: path.join(files, 'agent.apk'),
        AUTO_FILE: path.join(dir, 'auto.json'), RECOVERY_TOKEN_FILE: path.join(dir, 'recovery.token') } });

    // Wait for the startup poll's warm-up download to land. server.js logs "[apk] mirrored" in the same synchronous
    // block that publishes the file, so any request answered after this line sees the post-download state.
    let log = '';
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('APK never mirrored; supervisor output:\n' + log)), 10000);
      const onExit = (code) => { clearTimeout(timer); reject(new Error(`supervisor exited (${code}):\n${log}`)); };
      const onData = (d) => { log += d; if (log.includes('[apk] mirrored')) { clearTimeout(timer); child.off('exit', onExit); resolve(); } };
      child.stdout.on('data', onData);
      child.stderr.on('data', onData);
      child.on('exit', onExit);
    });

    const status = await statusAt(port, path.join(dir, 'recovery.token'));
    a.equal(status.verified, true, 'the fake release verifies against the throwaway key');
    a.deepEqual({ versionCode: status.apk && status.apk.versionCode, available: status.apk && status.apk.available },
      { versionCode: 999, available: true }, '/update/status must say available once the APK is being served');
    a.equal(releaseCalls, 1, 'the refresh comes from the download itself, not from another poll');

    // publishApk runs in the same synchronous block as the "[apk] mirrored" line, so it has finished by now.
    a.ok(fs.lstatSync(path.join(files, 'agent.apk')).isFile(), 'PUBLISH_APK_TO is a regular file, not the planted link');
    a.ok(fs.readFileSync(path.join(files, 'agent.apk')).equals(apk), 'the verified APK is published to PUBLISH_APK_TO');
    a.equal(fs.readFileSync(outside, 'utf8'), 'NOT AN APK', 'the planted link was not written through');
    a.deepEqual(fs.readdirSync(files).sort(), ['agent.apk', 'agent.apk.tmp'],
      'no temp file is left behind, and the stale one that appeared before the publish is gone');
  });

// --- Shared harness for the process-level tests below: a free port, and server.js spawned with a clean env. ---
function freePort() {
  const http = require('http');
  return new Promise((r) => { const s = http.createServer().listen(0, '127.0.0.1', () => { const p = s.address().port; s.close(() => r(p)); }); });
}
/** The whole /update/status of the supervisor on `port`, asked with the recovery token in `tokenFile` (signed out and
 *  without it, the answer is the public view). */
async function statusAt(port, tokenFile) {
  const token = require('fs').readFileSync(tokenFile, 'utf8').trim();
  return (await fetch(`http://127.0.0.1:${port}/update/status`, { headers: { 'X-Recovery-Token': token } })).json();
}
/** Spawn server.js with `env` (merged over a minimal safe base) and resolve once `until` appears in its output.
 *  Returns { child, port, log(), status() } (status: statusAt). The caller's tt.after must kill it (use stopChild). It
 *  leads its own process group, with the scripts it runs (self-update.sh, apply.sh and their stubs), so stopChild can end
 *  them all. */
async function spawnSupervisor(dir, env, until, extraArgs = [], attempt = 1) {
  const path = require('path');
  const port = await freePort();
  const childEnv = { ...process.env, GITHUB_REPO: '', GITHUB_TOKEN: '', SUPERVISOR_PORT: String(port), SUPERVISOR_BIND: '127.0.0.1',
    APPLY_SUPPORTED: '0', AUTO_UPDATE: '0', UPDATE_CHANNEL: 'stable', POLL_INTERVAL_HOURS: '6', CURRENT_VERSION: '0.0.0',
    MANIFEST_PUBKEY: path.join(dir, 'none.pub'), APK_CACHE_DIR: path.join(dir, 'apk'), PUBLISH_APK_TO: '',
    AUTO_FILE: path.join(dir, 'auto.json'), RECOVERY_TOKEN_FILE: path.join(dir, 'recovery.token'),
    COMPOSE_PROJECT_DIR: path.join(dir, 'no-project'), ...env };
  const child = cp.spawn(process.execPath, [...extraArgs, path.join(__dirname, 'server.js')], {
    stdio: ['ignore', 'pipe', 'pipe'], detached: true, env: childEnv });
  let log = '';
  const onData = (d) => { log += d; };
  child.stdout.on('data', onData);
  child.stderr.on('data', onData);
  try {
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error(`never saw ${until}; supervisor output:\n` + log)), 10000);
      const onExit = (code) => { clearTimeout(timer); reject(new Error(`supervisor exited (${code}):\n${log}`)); };
      const check = () => { if (until.test(log)) { clearTimeout(timer); child.off('exit', onExit); child.stdout.off('data', check); child.stderr.off('data', check); resolve(); } };
      child.stdout.on('data', check);
      child.stderr.on('data', check);
      child.on('exit', onExit);
      check();
    });
  } catch (e) {
    await stopChild(child); // never leave a supervisor running (it would keep the test runner alive)
    // freePort() can't hold the port until the child binds it: another suite may take it first. Try another one.
    if (attempt < 3 && /EADDRINUSE/.test(log)) return spawnSupervisor(dir, env, until, extraArgs, attempt + 1);
    throw e;
  }
  groups.add(child.pid);
  return { child, port, log: () => log, status: () => statusAt(port, childEnv.RECOVERY_TOKEN_FILE) };
}
/** Process groups of the supervisors still up: killed if the run is interrupted (they are not in the terminal's group). */
const groups = new Set();
for (const sig of ['SIGINT', 'SIGTERM']) {
  process.once(sig, () => {
    for (const g of groups) try { process.kill(-g, 'SIGKILL'); } catch { /* gone */ }
    process.kill(process.pid, sig); // and end as the signal would have
  });
}
/** Whether a process of group `pgid` still runs (a zombie has stopped writing). Linux /proc; elsewhere it can't tell. */
function groupRuns(pgid) {
  const fs = require('fs');
  if (!fs.existsSync('/proc/self/stat')) return false;
  return fs.readdirSync('/proc').some((p) => {
    let stat;
    try { stat = fs.readFileSync(`/proc/${p}/stat`, 'utf8'); } catch { return false; } // not a pid, or just gone
    const [state, , pgrp] = stat.slice(stat.lastIndexOf(')') + 2).split(' ');
    return +pgrp === pgid && state !== 'Z';
  });
}
/** Stop a supervisor and every script it started. Killing server.js alone leaves a self-update.sh or apply.sh running,
 *  still writing in the deploy dir the after hook then removes (ENOTEMPTY), or into the next supervisor's run. A child
 *  that leads no group (a lock holder) is stopped alone. */
async function stopChild(child) {
  if (!child) return;
  groups.delete(child.pid);
  const exited = child.exitCode === null && child.signalCode === null && new Promise((r) => child.once('exit', r));
  try { process.kill(-child.pid, 'SIGKILL'); } catch { child.kill('SIGKILL'); }
  await exited;
  const end = Date.now() + 5000;
  while (groupRuns(child.pid)) {
    if (Date.now() > end) throw new Error(`process group ${child.pid} still runs 5 s after SIGKILL`);
    await new Promise((r) => setTimeout(r, 10));
  }
}
async function waitFor(fn, what, ms = 10000) {
  const end = Date.now() + ms;
  for (;;) {
    const v = await fn();
    if (v) return v;
    if (Date.now() > end) throw new Error('timed out waiting for ' + what);
    await new Promise((r) => setTimeout(r, 50));
  }
}
/** PATH (the deploy's own, after it) with a `bash` that runs the shell command `wait` first when its arguments match
 *  the case pattern `when`. */
function slowBash(dir, PATH, when, wait) {
  const fs = require('fs'), path = require('path');
  const bin = path.join(dir, 'slow-bash-bin');
  fs.mkdirSync(bin, { recursive: true });
  const bash = cp.execFileSync('sh', ['-c', 'command -v bash']).toString().trim();
  fs.writeFileSync(path.join(bin, 'bash'), `#!/bin/sh\ncase "$*" in ${when}) ${wait} ;; esac\nexec ${bash} "$@"\n`, { mode: 0o755 });
  return bin + path.delimiter + PATH;
}
/** A `bash` that answers `rollback.sh --check` a second late, as on a slow disk: a status published before the check
 *  lands still names the backup from before the run. `hang`: it never answers. */
const slowRollbackCheck = (dir, PATH, hang = false) =>
  slowBash(dir, PATH, '*/rollback.sh" --check"', hang ? 'exec sleep 600' : 'sleep 1');

/** A --require preload that maps logical https origins (FAKE_ORIGINS: {"https://api.github.com": "http://127.0.0.1:N/api",
 *  ...}) onto local http servers. server.js keeps seeing the real https URLs (so its https-only and api.github.com
 *  rules apply unchanged); only the socket goes to the fake. */
function writePreload(dir) {
  const p = require('path').join(dir, 'fake-origins.js');
  require('fs').writeFileSync(p, `const f = globalThis.fetch;
const m = JSON.parse(process.env.FAKE_ORIGINS || '{}');
globalThis.fetch = (u, o) => {
  let s = String(u);
  for (const [k, v] of Object.entries(m)) if (s === k || s.startsWith(k + '/')) { s = v + s.slice(k.length); break; }
  return f(s, o);
};
`);
  return p;
}

/** A fake GitHub for owner/repo o/r with one signed release `version` (throwaway minisign key → `pub`), on three
 *  logical origins: the API (https://api.github.com), the web (https://github.com, browser_download_url) and the CDN
 *  the asset API redirects to (https://cdn.test). opts.privateRepo: browser URLs 404 and the asset API needs
 *  `Bearer <opts.token>` + octet-stream; opts.apk: a Buffer published as mdmesh-agent.apk; opts.failAfter: the releases
 *  list answers 500 once it has been served that many times. opts.older: { version, apk, versionCode, unlisted,
 *  otherKey } a second, older signed release listed after it (the running one, say), or only found by its tag
 *  (unlisted), or signed with another key (otherKey); opts.securityReleases: the manifest's. Every release is also served by tag (/releases/tags/<tag>).
 *  `control` changes answers while the test runs (below). The CDN refuses any request carrying Authorization. */
async function fakeGitHub(dir, opts) {
  const fs = require('fs'), path = require('path'), http = require('http'), crypto = require('crypto');
  const kd = fs.mkdtempSync(path.join(dir, 'gh-'));
  cp.execFileSync('minisign', ['-G', '-W', '-p', path.join(kd, 'k.pub'), '-s', path.join(kd, 'k.key')], { stdio: 'ignore' });
  // One signed release: its tag and its assets' bytes. Pinned images under the default owner unless o.images says
  // otherwise (null: a manifest without digests).
  const release = (o, versionCode) => {
    const manifest = { version: o.version, channel: 'stable', components: { platforms: o.platforms || PLATFORMS } };
    const images = o.images === undefined ? PIN : o.images;
    if (images) manifest.components.images = images;
    if (o.securityReleases) manifest.securityReleases = o.securityReleases;
    if (o.apk) manifest.components.apk = { file: 'mdmesh-agent.apk', versionCode, sha256: crypto.createHash('sha256').update(o.apk).digest('hex') };
    const f = path.join(kd, `manifest-${o.version}.json`);
    fs.writeFileSync(f, JSON.stringify(manifest));
    cp.execFileSync('minisign', ['-S', '-s', path.join(kd, 'k.key'), '-m', f], { stdio: 'ignore' });
    const bytes = { 'manifest.json': fs.readFileSync(f), 'manifest.json.minisig': fs.readFileSync(f + '.minisig') };
    if (o.apk) bytes['mdmesh-agent.apk'] = o.apk;
    // Also signed by another key (a fork that rotated its key), served while control.otherKey holds its tag.
    return { tag: 'v' + o.version, bytes, otherSig: o.otherKey === undefined ? null : otherKeySig(f) };
  };
  const otherKeySig = (f) => {
    const k = path.join(kd, 'other');
    cp.execFileSync('minisign', ['-G', '-W', '-p', k + '.pub', '-s', k + '.key'], { stdio: 'ignore' });
    cp.execFileSync('minisign', ['-S', '-s', k + '.key', '-m', f, '-x', f + '.other'], { stdio: 'ignore' });
    return fs.readFileSync(f + '.other');
  };
  const rels = [release(opts, 999), ...(opts.older ? [release(opts.older, opts.older.versionCode || 998)] : [])];
  const tag = rels[0].tag;
  const listed = rels.filter((x, i) => i === 0 || !opts.older.unlisted);
  // control: down (every request answers 500), tagStatus (the by-tag lookup answers it), tagDelayMs (and only after
  // that long), fail (a Set of <tag>/<name> assets whose downloads answer 500).
  // hide: a Set of tags that aren't published yet (not listed, 404 by tag).
  // otherKey: a Set of tags whose manifest is served with the other key's signature (opts.older.otherKey: from the start).
  // listDelayMs: the release list answers only after that long; apkDelayMs: so do agent APK downloads.
  const control = { down: false, tagStatus: null, tagDelayMs: 0, listDelayMs: 0, apkDelayMs: 0, fail: new Set(), hide: new Set(),
    otherKey: new Set(opts.older && opts.older.otherKey ? ['v' + opts.older.version] : []) };
  const relJson = (r) => ({ tag_name: r.tag, html_url: 'https://github.com/o/r/releases/tag/' + r.tag,
    assets: Object.keys(r.bytes).map((name) => ({ name,
      url: 'https://api.github.com/repos/o/r/releases/assets/' + encodeURIComponent(`${r.tag}/${name}`),
      browser_download_url: `https://github.com/o/r/releases/download/${r.tag}/${name}` })) });
  // An asset's id in the API and CDN URLs: <tag>/<name>, so two releases' manifest.json stay apart.
  const byId = (id) => {
    const [t, ...n] = id.split('/'); const r = rels.find((x) => x.tag === t);
    return r && (n.join('/') === 'manifest.json.minisig' && control.otherKey.has(t) ? r.otherSig : r.bytes[n.join('/')]);
  };
  // tags: by-tag lookups; got: the <tag>/<name> of every asset download answered (CDN or web).
  const hits = { releases: 0, api: [], web: 0, cdn: [], tags: 0, got: [] };
  const missing = new Set(opts.missing || []); // listed in the release, but 404 wherever it is downloaded
  const server = http.createServer(async (req, res) => {
    const u = req.url;
    const assetsPrefix = '/api/repos/o/r/releases/assets/';
    if (control.down) { res.statusCode = 500; res.end(); return; }
    if (u.startsWith('/api/repos/o/r/releases/tags/')) {
      const t = decodeURIComponent(u.slice('/api/repos/o/r/releases/tags/'.length));
      hits.tags++;
      const found = rels.find((x) => x.tag === t && !control.hide.has(x.tag));
      if (control.tagDelayMs) await new Promise((res2) => setTimeout(res2, control.tagDelayMs));
      if (control.tagStatus) { res.statusCode = control.tagStatus; res.end(); return; }
      if (!found) { res.statusCode = 404; res.end(); return; }
      res.setHeader('content-type', 'application/json');
      res.end(JSON.stringify(relJson(found)));
    } else if (u.startsWith(assetsPrefix)) {
      const id = decodeURIComponent(u.slice(assetsPrefix.length));
      hits.api.push({ auth: req.headers.authorization || null, accept: req.headers.accept || null });
      if (opts.privateRepo && (req.headers.authorization !== 'Bearer ' + opts.token || req.headers.accept !== 'application/octet-stream')) {
        res.statusCode = 404; res.end(); return;
      }
      res.writeHead(302, { location: `https://cdn.test/signed/${encodeURIComponent(id)}?X-Amz-Signature=abc` });
      res.end('redirect body');
    } else if (u.startsWith('/api/repos/o/r/releases')) {
      hits.releases++;
      if (control.listDelayMs) await new Promise((res2) => setTimeout(res2, control.listDelayMs));
      if (opts.failAfter != null && hits.releases > opts.failAfter) { res.statusCode = 500; res.end(); return; }
      res.setHeader('content-type', 'application/json');
      res.end(JSON.stringify(listed.filter((x) => !control.hide.has(x.tag)).map(relJson)));
    } else if (u.startsWith('/web/o/r/releases/download/')) {
      hits.web++;
      const id = decodeURIComponent(u.slice('/web/o/r/releases/download/'.length));
      const name = id.split('/').pop();
      if (control.apkDelayMs && id.endsWith('.apk')) await new Promise((res2) => setTimeout(res2, control.apkDelayMs));
      if (control.fail.has(id)) { res.statusCode = 500; res.end(); return; }
      if (opts.privateRepo || !byId(id) || missing.has(name)) { res.statusCode = 404; res.end(); return; }
      hits.got.push(id);
      res.end(byId(id));
    } else if (u.startsWith('/cdn/signed/')) {
      hits.cdn.push({ auth: req.headers.authorization || null });
      if (req.headers.authorization) { res.statusCode = 400; res.end('auth header forwarded'); return; }
      const id = decodeURIComponent(u.slice('/cdn/signed/'.length).replace(/\?.*$/, ''));
      if (control.apkDelayMs && id.endsWith('.apk')) await new Promise((res2) => setTimeout(res2, control.apkDelayMs));
      if (control.fail.has(id)) { res.statusCode = 500; res.end(); return; }
      if (byId(id) && !missing.has(id.split('/').pop())) { hits.got.push(id); res.end(byId(id)); } else { res.statusCode = 404; res.end(); }
    } else { res.statusCode = 404; res.end(); }
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const base = `http://127.0.0.1:${server.address().port}`;
  return {
    hits, tag, control, pub: path.join(kd, 'k.pub'), preload: writePreload(dir),
    env: { GITHUB_REPO: 'o/r', MANIFEST_PUBKEY: path.join(kd, 'k.pub'),
      FAKE_ORIGINS: JSON.stringify({ 'https://api.github.com': base + '/api', 'https://github.com': base + '/web', 'https://cdn.test': base + '/cdn' }) },
    close: async () => { server.closeAllConnections(); await new Promise((r) => server.close(r)); },
  };
}

/** A fake MDMesh server for authorizeApply, shaped like the real one. JSESSIONID=abc is the admin of a private-mode
 *  (single-customer) install: role 2 in customer 1, not a super-admin, and the deployment's operator.
 *  JSESSIONID=root is a super-admin. JSESSIONID=orgadmin is a customer's admin (role 2, customer 5) on a
 *  multi-customer install. All three hold the settings permission; deploymentAdmin in /rest/private/users/current
 *  tells them apart. With { legacy: true } it answers like a 0.3.7 server: no deploymentAdmin field, and
 *  JSESSIONID=noshape is a user whose answer lacks customerId. Anything else is 403 (AuthFilter: no session). */
async function fakeAuthz({ legacy = false } = {}) {
  const http = require('http');
  const users = {
    abc: { id: 1, login: 'admin', customerId: 1, superAdmin: false, deploymentAdmin: true,
      userRole: { id: 2, superAdmin: false } },
    root: { id: 2, login: 'superadmin', customerId: 2, superAdmin: true, deploymentAdmin: true,
      userRole: { id: 1, superAdmin: true } },
    orgadmin: { id: 10, login: 'tenant', customerId: 5, superAdmin: false, deploymentAdmin: false,
      userRole: { id: 2, superAdmin: false } },
    noshape: { id: 11, login: 'odd', deploymentAdmin: true, userRole: { id: 2, superAdmin: false } },
  };
  const server = http.createServer((req, res) => {
    res.setHeader('content-type', 'application/json');
    const m = /(?:^|;\s*)JSESSIONID=([^;]+)/.exec(req.headers.cookie || '');
    const user = m && Object.prototype.hasOwnProperty.call(users, m[1]) ? { ...users[m[1]] } : null;
    if (!user) { res.statusCode = 403; res.end(); return; }
    if (legacy) delete user.deploymentAdmin;
    if (req.url === '/rest/private/users/all') { res.end(JSON.stringify({ status: 'OK', data: [] })); return; } // 0.3.7's old rule: never asked
    if (req.url === '/rest/private/users/current') { res.end(JSON.stringify({ status: 'OK', data: user })); return; }
    res.statusCode = 404; res.end();
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  return { base: `http://127.0.0.1:${server.address().port}`,
    close: async () => { server.closeAllConnections(); await new Promise((r) => server.close(r)); } };
}
const ADMIN = { 'X-MDMesh-Console': '1', Cookie: 'JSESSIONID=abc', 'content-type': 'application/json' };
const ORG_ADMIN = { ...ADMIN, Cookie: 'JSESSIONID=orgadmin' };
const UPDATE_ROUTES = [['/update/apply'], ['/update/rollback'], ['/update/auto', { auto: true }], ['/update/check']];

t.test('deploymentAdminVerdict: the server\'s users/current answer decides; no field means an older server', () => {
  a.equal(deploymentAdminVerdict({ status: 'OK', data: { superAdmin: false, deploymentAdmin: true } }), true);
  a.equal(deploymentAdminVerdict({ status: 'OK', data: { superAdmin: true, deploymentAdmin: false } }), false,
    'the server\'s verdict wins');
  a.equal(deploymentAdminVerdict({ status: 'OK', data: { deploymentAdmin: 'true' } }), false, 'a string is not true');
  a.equal(deploymentAdminVerdict({ status: 'OK', data: { superAdmin: true } }), null, 'a server before 0.3.8');
  a.equal(deploymentAdminVerdict({ status: 'OK', data: [] }), false, 'the users/all shape');
  a.equal(deploymentAdminVerdict({ status: 'OK', data: null }), false, 'no user in the session');
  a.equal(deploymentAdminVerdict({ status: 'ERROR', data: { deploymentAdmin: true } }), false);
  a.equal(deploymentAdminVerdict(null), false);
  a.equal(deploymentAdminVerdict('OK'), false);
});

t.test('legacyDeploymentAdmin: before 0.3.8, only a super-admin or the org admin of customer 1; missing fields refuse', () => {
  const ok = (data) => legacyDeploymentAdmin({ status: 'OK', data });
  a.equal(ok({ customerId: 2, userRole: { id: 1, superAdmin: true } }), true, 'a super-admin');
  a.equal(ok({ customerId: 1, userRole: { id: 2, superAdmin: false } }), true, 'the private-mode operator');
  a.equal(ok({ customerId: 5, userRole: { id: 2, superAdmin: false } }), false, 'another customer\'s org admin');
  a.equal(ok({ customerId: 1, userRole: { id: 3, superAdmin: false } }), false, 'a user role in customer 1');
  a.equal(ok({ customerId: 1, userRole: { id: 7, superAdmin: false } }), false, 'a custom role, even with settings');
  a.equal(ok({ userRole: { id: 2, superAdmin: false } }), false, 'no customerId');
  a.equal(ok({ customerId: '1', userRole: { id: 2 } }), false, 'a string customerId');
  a.equal(ok({ customerId: 1, userRole: { superAdmin: false } }), false, 'no role id');
  a.equal(ok({ customerId: 1, userRole: { id: '2' } }), false, 'a string role id');
  a.equal(ok({ customerId: 1, userRole: { id: 1, superAdmin: 'true' } }), false, 'a string is not true');
  a.equal(ok({ customerId: 1 }), false, 'no role');
  a.equal(ok({ customerId: 1, userRole: [] }), false, 'a role array');
  a.equal(ok(null), false, 'no user');
  a.equal(ok([]), false, 'the users/all shape');
  a.equal(legacyDeploymentAdmin({ status: 'ERROR', data: { customerId: 1, userRole: { id: 2 } } }), false);
  a.equal(legacyDeploymentAdmin(null), false);
});

t.test('publicStatus: the version and a run\'s progress, while it runs and for 15 minutes after it ends, never its error', () => {
  const now = Date.parse('2026-12-17T12:00:00Z'), min = 60 * 1000;
  const run = { phase: 'pull', fromVersion: '0.6.0', toVersion: '0.6.1', trigger: 'auto', startedAt: now - 30 * min,
    finishedAt: null, error: 'pull failed once' };
  const { error, ...shown } = run;
  const of = (apply) => publicStatus({ current: '0.6.0', applySupported: true, latest: '0.6.1', updateAvailable: true,
    error: 'github 500', missedSecurity: ['0.6.1'], rollback: { to: '0.5.9', from: '0.6.0', takenAt: 1 }, auto: true,
    autoSkipped: '0.6.1', refused: null, apk: null, release: null, supervisorUpdate: null, apply }, now);
  a.deepEqual(of(run), { view: 'public', applySupported: true, current: '0.6.0', apply: shown }, 'running: ' + error);
  const ended = (ago) => ({ ...run, phase: 'failed', finishedAt: now - ago * min });
  a.deepEqual(of(ended(10)).apply, { ...shown, phase: 'failed', finishedAt: now - 10 * min }, 'ended 10 minutes ago');
  a.equal(of(ended(20)).apply, null, 'ended 20 minutes ago: last-run.json would keep it public for days');
  a.equal(of(null).apply, null);
});

t.test('update routes need an admin who may manage the deployment: a customer admin of a multi-customer install is refused everywhere',
  { timeout: 20000 }, async (tt) => {
    const fs = require('fs'), os = require('os'), path = require('path');
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'sup-superadmin-'));
    let sup = null, authz = null;
    tt.after(async () => { await stopChild(sup && sup.child); if (authz) await authz.close(); fs.rmSync(dir, { recursive: true, force: true }); });
    authz = await fakeAuthz();
    sup = await spawnSupervisor(dir, { APPLY_SUPPORTED: '1', SERVER_BASE: authz.base }, /supervisor on/);
    const url = (p) => `http://127.0.0.1:${sup.port}${p}`;
    for (const [route, body] of UPDATE_ROUTES) {
      const r = await fetch(url(route), { method: 'POST', headers: ORG_ADMIN, body: body && JSON.stringify(body) });
      a.equal(r.status, 401, route + ' refuses a customer admin');
    }
    for (const cookie of ['', 'JSESSIONID=unknown', 'other=1']) {
      const r = await fetch(url('/update/auto'), { method: 'POST', headers: { ...ADMIN, Cookie: cookie }, body: '{"auto":true}' });
      a.equal(r.status, 401, 'cookie ' + JSON.stringify(cookie));
    }
    const s = await sup.status();
    a.equal(s.apply, null, 'nothing started');
    a.equal(s.auto, false, 'auto-update unchanged');
    a.ok(!fs.existsSync(path.join(dir, 'auto.json')), 'nothing saved');

    // The private-mode operator (role 2, no super-admin) and a super-admin pass the same gate.
    for (const headers of [ADMIN, { ...ADMIN, Cookie: 'JSESSIONID=root' }]) {
      const ok = await fetch(url('/update/auto'), { method: 'POST', headers, body: '{"auto":false}' });
      a.equal(ok.status, 200, headers.Cookie);
      a.equal((await fetch(url('/update/check'), { method: 'POST', headers })).status, 200, headers.Cookie);
    }
  });

t.test('against a server before 0.3.8 (no deploymentAdmin) the operator can still apply the release that brings it, '
  + 'and another customer\'s admin can\'t', { timeout: 20000 }, async (tt) => {
    const fs = require('fs'), os = require('os'), path = require('path');
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'sup-legacyauthz-'));
    let sup = null, authz = null;
    tt.after(async () => { await stopChild(sup && sup.child); if (authz) await authz.close(); fs.rmSync(dir, { recursive: true, force: true }); });
    authz = await fakeAuthz({ legacy: true });
    sup = await spawnSupervisor(dir, { APPLY_SUPPORTED: '1', SERVER_BASE: authz.base }, /supervisor on/);
    const url = (p) => `http://127.0.0.1:${sup.port}${p}`;
    for (const headers of [ADMIN, { ...ADMIN, Cookie: 'JSESSIONID=root' }]) {
      a.equal((await fetch(url('/update/auto'), { method: 'POST', headers, body: '{"auto":false}' })).status, 200,
        headers.Cookie);
    }
    for (const cookie of ['JSESSIONID=orgadmin', 'JSESSIONID=noshape', 'JSESSIONID=nobody']) {
      for (const [route, body] of UPDATE_ROUTES) {
        const r = await fetch(url(route), { method: 'POST', headers: { ...ADMIN, Cookie: cookie },
          body: body && JSON.stringify(body) });
        a.equal(r.status, 401, route + ' refuses ' + cookie);
      }
    }
    const s = await sup.status();
    a.equal(s.apply, null, 'nothing started');
  });

t.test('/update/status: the whole status for any signed-in user or the recovery token; anyone else gets only the public '
  + 'view, without the run\'s error, the rollback or the missed security releases', { skip: !HAS_MINISIGN && 'minisign not installed',
  timeout: 30000 }, async (tt) => {
  const fs = require('fs'), path = require('path');
  const d = makeDeploy('SERVER_VERSION=0.0.2\nWEB_VERSION=0.0.2\nCURRENT_VERSION=0.0.2\n');
  armBackup(d, 'SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n', '0.0.2');
  // The last run, restored from last-run.json: an automatic update to 0.0.2 that failed a minute ago.
  const run = { phase: 'failed', fromVersion: '0.0.1', toVersion: '0.0.2', trigger: 'auto', startedAt: Date.now() - 120000,
    finishedAt: Date.now() - 60000, error: 'the health check failed' };
  fs.writeFileSync(path.join(d.dir, 'last-run.json'), JSON.stringify({ ...run, leftOn: '0.0.2' }));
  let gh = null, sup = null, authz = null;
  tt.after(async () => {
    await stopChild(sup && sup.child); if (gh) await gh.close(); if (authz) await authz.close();
    fs.rmSync(d.dir, { recursive: true, force: true });
  });
  gh = await fakeGitHub(d.dir, { version: '0.0.4', securityReleases: ['0.0.3'] });
  authz = await fakeAuthz();
  sup = await spawnSupervisor(d.dir, { ...d.env, ...gh.env, APPLY_SUPPORTED: '1', SERVER_BASE: authz.base }, /supervisor on/,
    ['--require', gh.preload]);
  const full = await waitFor(async () => { const x = await sup.status(); return x.checkedAt && x.rollback && x; }, 'the poll');
  a.deepEqual([full.missedSecurity, full.apply.error, full.rollback.to], [['0.0.3'], run.error, '0.0.1'], sup.log());
  // No X-MDMesh-Console: the console's read doesn't send it.
  const get = (headers) => fetch(`http://127.0.0.1:${sup.port}/update/status`, { headers });
  const r = await get({});
  a.equal(r.headers.get('cache-control'), 'no-store', 'the answer depends on the caller');
  const { error, ...shown } = run;
  a.deepEqual(await r.json(), { view: 'public', applySupported: true, current: '0.0.2', apply: shown });

  const token = fs.readFileSync(path.join(d.dir, 'recovery.token'), 'utf8').trim();
  const cases = [['JSESSIONID=nobody (not signed in)', { Cookie: 'JSESSIONID=nobody' }, false],
    ['a wrong token', { 'X-Recovery-Token': 'x'.repeat(token.length) }, false],
    ['the token', { 'X-Recovery-Token': token }, true], ['the admin', { Cookie: 'JSESSIONID=abc' }, true],
    ['a customer\'s admin, who may not update but sees the status in the console', { Cookie: 'JSESSIONID=orgadmin' }, true]];
  for (const [who, headers, whole] of cases) {
    const s = await (await get(headers)).json();
    a.deepEqual(whole ? [s.view, s.missedSecurity, s.apply.error] : [s.view, s.missedSecurity, 'error' in s.apply],
      whole ? [undefined, ['0.0.3'], run.error] : ['public', undefined, false], who);
  }
});

t.test('/update/status: a session the server can\'t confirm within 3 s (it is down, or starting and hanging) gets the '
  + 'public view', { timeout: 30000 }, async (tt) => {
  const fs = require('fs'), os = require('os'), path = require('path'), http = require('http');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'sup-hung-'));
  // A starting Tomcat: it accepts the connection and answers nothing.
  const hung = http.createServer(() => {});
  await new Promise((r) => hung.listen(0, '127.0.0.1', r));
  let sup = null;
  tt.after(async () => {
    await stopChild(sup && sup.child); hung.closeAllConnections(); await new Promise((r) => hung.close(r));
    fs.rmSync(dir, { recursive: true, force: true });
  });
  for (const base of ['http://127.0.0.1:9', `http://127.0.0.1:${hung.address().port}`]) {
    sup = await spawnSupervisor(dir, { SERVER_BASE: base }, /supervisor on/);
    const t0 = Date.now();
    const s = await (await fetch(`http://127.0.0.1:${sup.port}/update/status`, { headers: { Cookie: 'JSESSIONID=abc' } })).json();
    a.equal(s.view, 'public', base);
    a.ok(Date.now() - t0 < 6000, `${base}: answered after ${Date.now() - t0} ms`);
    await stopChild(sup.child);
  }
});

t.test('private repo: with GITHUB_TOKEN the manifest, signature and APK come through the asset API URL, and the token '
  + 'never reaches the CDN it redirects to', { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async (tt) => {
  const fs = require('fs'), os = require('os'), path = require('path'), crypto = require('crypto');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'sup-priv-'));
  let gh = null, sup = null;
  tt.after(async () => { await stopChild(sup && sup.child); if (gh) await gh.close(); fs.rmSync(dir, { recursive: true, force: true }); });
  const TOKEN = 'ghp_TESTTOKEN_' + crypto.randomBytes(6).toString('hex');
  // Private-repo GitHub: browser_download_url is always 404; the asset API URL needs the token + octet-stream, then
  // 302s to https://cdn.test, which refuses any request carrying Authorization.
  gh = await fakeGitHub(dir, { version: '9.9.9', privateRepo: true, token: TOKEN, apk: crypto.randomBytes(2048) });
  sup = await spawnSupervisor(dir, { ...gh.env, GITHUB_TOKEN: TOKEN, CURRENT_VERSION: '9.9.0' }, /\[apk\] mirrored/, ['--require', gh.preload]);
  const status = await sup.status();
  a.equal(status.verified, true, 'the private release verifies:\n' + sup.log());
  a.equal(status.updateAvailable, true);
  a.equal(status.apk && status.apk.available, true, 'the APK was mirrored through the API URL');
  a.equal(gh.hits.api.length, 3, 'manifest, signature and APK all went through the asset API URL');
  a.ok(gh.hits.api.every((h) => h.auth === 'Bearer ' + TOKEN && h.accept === 'application/octet-stream'));
  a.equal(gh.hits.web, 0, 'browser_download_url is not used with a token');
  a.equal(gh.hits.cdn.length, 3);
  a.ok(gh.hits.cdn.every((h) => h.auth === null), 'no request to the CDN carried the token');
  a.ok(!sup.log().includes(TOKEN), 'the token never appears in the log');
});

t.test('an unverifiable release logs why (HTTP status / minisign), without secrets, and says so in /update/status',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async (tt) => {
    const fs = require('fs'), os = require('os'), path = require('path');
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'sup-bad-'));
    let gh = null, sup = null;
    tt.after(async () => { await stopChild(sup && sup.child); if (gh) await gh.close(); fs.rmSync(dir, { recursive: true, force: true }); });
    // Signed with the fake's key, verified against another one.
    cp.execFileSync('minisign', ['-G', '-W', '-p', path.join(dir, 'b.pub'), '-s', path.join(dir, 'b.key')], { stdio: 'ignore' });
    gh = await fakeGitHub(dir, { version: '9.9.9' });
    sup = await spawnSupervisor(dir, { ...gh.env, MANIFEST_PUBKEY: path.join(dir, 'b.pub') }, /\[verify\]/, ['--require', gh.preload]);
    a.match(sup.log(), /\[verify\] .*minisign.*key id/i, 'a wrong-key signature is logged with minisign\'s own reason');
    let status = await sup.status();
    a.equal(status.verified, false);
    // Every signed-in user's console shows the error: the kind of failure only, never upstream output.
    a.equal(status.error, 'manifest not verified: minisign signature check failed (details in the supervisor log)');
    await stopChild(sup.child);
    await gh.close();

    gh = await fakeGitHub(dir, { version: '9.9.9', missing: ['manifest.json.minisig'] });
    sup = await spawnSupervisor(dir, { ...gh.env }, /\[verify\]/, ['--require', gh.preload]);
    a.match(sup.log(), /\[verify\] .*manifest\.json\.minisig.*HTTP 404/, 'a missing asset is logged with its HTTP status');
    status = await sup.status();
    a.equal(status.error, 'manifest not verified: manifest.json.minisig: HTTP 404 (details in the supervisor log)');
    await stopChild(sup.child);
    await gh.close();

    // A private repo without GITHUB_TOKEN: the hint is for the operator's log, not the public status.
    gh = await fakeGitHub(dir, { version: '9.9.9', privateRepo: true, token: 'x' });
    sup = await spawnSupervisor(dir, { ...gh.env }, /\[verify\]/, ['--require', gh.preload]);
    a.match(sup.log(), /\[verify\] .*manifest\.json: HTTP 404.*GITHUB_TOKEN/);
    status = await sup.status();
    a.equal(status.error, 'manifest not verified: manifest.json: HTTP 404 (details in the supervisor log)');
  });

// --- Stub docker + curl for driving apply.sh / rollback.sh without a daemon. The stub docker logs every call (one line
// per call: its args) to $STUB_LOG and, for `compose exec -T postgres psql|pg_dump`, reads/writes stdio like the real
// thing. Failure knobs (env): STUB_FAIL_RE (egrep on the args → exit 1), STUB_PSQL_FAIL=1 (the restore psql, the one
// run with -c BEGIN, prints an ERROR and exits 3, as psql -v ON_ERROR_STOP=1 does). Like the real restore, the stub
// psql fails when its input does not end with the COMMIT apply.sh/rollback.sh add after a complete dump (they send a
// RAISE instead). curl succeeds unless STUB_CURL_FAIL=1. The edge (caddy) is up and stays up, unless STUB_EDGE says
// otherwise: "restarting" (its config doesn't load), "flapping" (it restarted between two looks), "dies-late" (up for
// the first two looks, then exited), or "gone" (no container); with STUB_EDGE_BAD_WEB, only while .env's WEB_VERSION starts with that value (an edge the new web image
// can't start, the old one can). ---
function makeStubs(dir) {
  const fs = require('fs'), path = require('path');
  const bin = path.join(dir, 'bin');
  fs.mkdirSync(bin, { recursive: true });
  fs.writeFileSync(path.join(bin, 'docker'), `#!/usr/bin/env bash
echo "$*" >> "$STUB_LOG"
# Failure knobs: STUB_RO_RE (the disk fills at this call: the project dir turns read-only, so sed -i can no longer
# write .env), STUB_KILL_RE (the supervisor dies here: apply.sh/rollback.sh is SIGKILLed; under GNU timeout, on a
# host, it is timeout's parent), STUB_HANG_RE (the call never ends: exec, so the TERM of its time limit ends it),
# STUB_FAIL_ONCE_RE (the first matching call fails, later ones succeed).
if [ -n "\${STUB_RO_RE:-}" ] && echo "$*" | grep -Eq "$STUB_RO_RE"; then chmod a-w .; fi
if [ -n "\${STUB_KILL_RE:-}" ] && echo "$*" | grep -Eq "$STUB_KILL_RE"; then
  p=$PPID; [ "$(cat /proc/$p/comm)" != timeout ] || read -r _ _ _ p _ < /proc/$p/stat; kill -9 "$p"; exit 1
fi
if [ -n "\${STUB_HANG_RE:-}" ] && echo "$*" | grep -Eq "$STUB_HANG_RE"; then exec sleep 120; fi
if [ -n "\${STUB_FAIL_ONCE_RE:-}" ] && [ ! -e "$STUB_LOG.once" ] && echo "$*" | grep -Eq "$STUB_FAIL_ONCE_RE"; then : > "$STUB_LOG.once"; echo "stub: forced failure (once): $*" >&2; exit 1; fi
if [ -n "\${STUB_FAIL_RE:-}" ] && echo "$*" | grep -Eq "$STUB_FAIL_RE"; then echo "stub: forced failure: $*" >&2; exit 1; fi
case "$*" in
  "compose config --images "*)
    # What compose resolves the image lines of docker-compose.release.yml to, from the .env in the project (cwd).
    # Like compose: the environment wins over .env.
    v() { if [ -n "\${!1:-}" ]; then printf '%s' "\${!1}"; else grep -E "^$1=" .env | tail -1 | cut -d= -f2-; fi; }
    o=$(v IMAGE_OWNER); o=\${o:-mdmesh-app}
    if [ "\${*: -1}" = supervisor ]; then echo "ghcr.io/$o/mdmesh-supervisor:$(v SUPERVISOR_VERSION)"; exit 0; fi
    if [ -n "\${STUB_CONFIG_IMAGES:-}" ]; then printf '%s\n' "$STUB_CONFIG_IMAGES"; exit 0; fi
    echo "ghcr.io/$o/mdmesh-server:$(v SERVER_VERSION)"; echo "ghcr.io/$o/mdmesh-web:$(v WEB_VERSION)";;
  "image inspect "*)
    # RepoDigests of the image named by the last argument: that very ref, unless STUB_REPO_DIGESTS says otherwise.
    printf '%s\n' "\${STUB_REPO_DIGESTS:-\${@: -1}}";;
  "compose ps -a -q caddy")
    edge=\${STUB_EDGE:-up}
    if [ -n "\${STUB_EDGE_BAD_WEB:-}" ] && ! grep -q "^WEB_VERSION=\${STUB_EDGE_BAD_WEB}" .env; then edge=up; fi
    [ "$edge" = gone ] || echo edge1;;
  "inspect --format "*)
    edge=\${STUB_EDGE:-up}
    if [ -n "\${STUB_EDGE_BAD_WEB:-}" ] && ! grep -q "^WEB_VERSION=\${STUB_EDGE_BAD_WEB}" .env; then edge=up; fi
    case "$edge" in
      restarting) echo "restarting 2026-11-01T00:00:00Z";;
      flapping) echo "running 2026-11-01T00:00:0$(grep -c '^inspect ' "$STUB_LOG")Z";;
      dies-late) if [ "$(grep -c '^inspect ' "$STUB_LOG")" -le 2 ]; then echo "running 2026-11-01T00:00:00Z"; else echo "exited 2026-11-01T00:00:00Z"; fi;;
      *) echo "running 2026-11-01T00:00:00Z";;
    esac;;
  # The supervisor (self-update.sh): its containers (STUB_SUP_IDS, default one), the running one's image
  # (STUB_SUP_IMAGE) and whether it still runs (STUB_OLD_RUNNING: true, false, gone, or down for no answer), the new one's state (STUB_NEW_STATE), and the
  # helper container (STUB_HELPER: running or exited; unset, there is none). docker wait (server.js) on the helper:
  # STUB_WAIT seconds until it exits, or down for no answer; unset, there is none.
  "compose ps -q supervisor"|"compose ps -a -q supervisor") printf '%s\n' \${STUB_SUP_IDS-sup1};;
  "wait "*) case "\${STUB_WAIT:-}" in
      '') echo "Error response from daemon: No such container: $2" >&2; exit 1;;
      down) echo "Cannot connect to the Docker daemon at unix:///var/run/docker.sock." >&2; exit 1;;
      *) sleep "$STUB_WAIT"; echo 0;;
    esac;;
  "container inspect "*)
    case "$*" in
      *-supervisor-update) [ -n "\${STUB_HELPER:-}" ] || { echo "Error: No such container" >&2; exit 1; }
                           [ "$STUB_HELPER" = running ] && echo true || echo false;;
      *Mounts*) echo "sha256:sup-image|/var/run/docker.sock|/srv/mdmesh|mdmesh_backups";;
      *RestartCount*) echo "\${STUB_NEW_STATE:-running healthy 0}";;
      *State.Running*) case "\${STUB_OLD_RUNNING:-true}" in
          gone) echo "Error response from daemon: No such container: sup1" >&2; exit 1;;
          down) echo "Cannot connect to the Docker daemon at unix:///var/run/docker.sock." >&2; exit 1;;
          *) echo "\${STUB_OLD_RUNNING:-true}";;
        esac;;
      *) echo "\${STUB_SUP_IMAGE:-ghcr.io/mdmesh-app/mdmesh-supervisor:0.0.1@sha256:old}";;
    esac;;
  *" pg_dump "*) echo "-- stub dump"; echo "SELECT 1;"; echo "-- PostgreSQL database dump complete";;
  *" psql "*"-c BEGIN "*)
    cat > "$STUB_LOG.stdin"
    if [ "\${STUB_PSQL_FAIL:-0}" = 1 ]; then echo 'psql:<stdin>:12: ERROR:  relation "x" does not exist' >&2; exit 3; fi
    if [ "$(tail -n1 "$STUB_LOG.stdin")" != "COMMIT;" ]; then echo 'psql:<stdin>:3: ERROR:  the backup is incomplete' >&2; exit 3; fi;;
esac
exit 0
`, { mode: 0o755 });
  // STUB_CURL_OK_TIMES=N: the first N calls succeed, then it fails (a server that stops answering).
  fs.writeFileSync(path.join(bin, 'curl'), '#!/usr/bin/env bash\n[ "${STUB_CURL_FAIL:-0}" = 1 ] && exit 7\n'
    + 'if [ -n "${STUB_CURL_OK_TIMES:-}${STUB_CURL_FAIL_AT:-}" ]; then n=0; [ ! -f "$STUB_LOG.curl" ] || n=$(cat "$STUB_LOG.curl"); n=$((n + 1)); echo "$n" > "$STUB_LOG.curl"; '
    + '[ -z "${STUB_CURL_OK_TIMES:-}" ] || [ "$n" -le "$STUB_CURL_OK_TIMES" ] || exit 7; [ "$n" != "${STUB_CURL_FAIL_AT:-}" ] || exit 7; fi\nexit 0\n', { mode: 0o755 });
  return bin;
}
/** A deploy dir (project/.env) + backups dir + stubs under a fresh temp dir. HEALTH_TIMEOUT is 5, not 1: healthy()
 *  counts whole seconds, so with 1 a loaded machine can cross the deadline before the first (stubbed, instant) probe.
 *  HEALTH_TIMEOUT_MIN=0 lifts the scripts' 30 s floor, so a failing health check (HEALTH_TIMEOUT 0) ends at once. */
function makeDeploy(envText) {
  const fs = require('fs'), os = require('os'), path = require('path');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'sup-sh-'));
  const project = path.join(dir, 'project'), backups = path.join(dir, 'backups');
  fs.mkdirSync(project); fs.mkdirSync(backups);
  fs.writeFileSync(path.join(project, '.env'), envText);
  const bin = makeStubs(dir);
  const log = path.join(dir, 'docker.log');
  fs.writeFileSync(log, '');
  const env = { ...process.env, PATH: bin + path.delimiter + process.env.PATH, STUB_LOG: log, COMPOSE_PROJECT_DIR: project,
    BACKUP_DIR: backups, HEALTH_TIMEOUT: '5', HEALTH_TIMEOUT_MIN: '0', HEALTH_URL: 'http://stub/health', EDGE_SETTLE: '0' };
  return { dir, project, backups, log, env,
    envFile: () => fs.readFileSync(path.join(project, '.env'), 'utf8'),
    calls: () => fs.readFileSync(log, 'utf8').split('\n').filter(Boolean) };
}
function runScript(name, args, env, as = {}) {
  const r = cp.spawnSync('bash', [require('path').join(__dirname, name), ...args], { env, encoding: 'utf8', timeout: 30000, ...as });
  return { code: r.status, out: r.stdout, err: r.stderr, all: r.stdout + r.stderr };
}
const V1 = 'SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n';
/** /backups as apply.sh leaves it once it switched .env to an update to `to`: `latest` names the snapshot of the
 *  versions it replaced (`snap`, plus UPDATED_TO=`to` unless null) and a complete dump. */
function armBackup(d, snap, to, sql = 'SELECT 1;\n-- PostgreSQL database dump complete\n', stamp = '20260927-120000') {
  const fs = require('fs'), path = require('path');
  fs.writeFileSync(path.join(d.backups, 'latest'), stamp + '\n');
  fs.writeFileSync(path.join(d.backups, stamp + '.env'), snap + (to ? `UPDATED_TO=${to}\n` : ''));
  fs.writeFileSync(path.join(d.backups, stamp + '.sql'), sql);
}

/**
 * runScript for a test that makes a write or the lock fail with file modes (a full disk, a lock that can't be opened).
 * File modes don't bind root, and CI runs these tests as root in the supervisor image, so there the script runs as
 * nobody, owning the deploy, or the test would pass without the failure ever happening.
 */
function runScriptUnprivileged(d, name, args, env) {
  if (process.getuid() !== 0) return runScript(name, args, env);
  cp.execFileSync('chown', ['-R', '65534:65534', d.dir]);
  return runScript(name, args, env, { uid: 65534, gid: 65534 });
}

t.test('supervisor start: CURRENT_VERSION comes from the project .env (what apply/rollback write), not the stale container env',
  { timeout: 20000 }, async (tt) => {
    const fs = require('fs'), path = require('path');
    const d = makeDeploy('SERVER_VERSION=0.0.2\nCURRENT_VERSION=0.0.2\n');
    let sup = null;
    tt.after(async () => { await stopChild(sup && sup.child); fs.rmSync(d.dir, { recursive: true, force: true }); });
    const status = async () => sup.status();

    // A restart after an apply: the container env still says 0.0.1, .env says 0.0.2.
    sup = await spawnSupervisor(d.dir, { APPLY_SUPPORTED: '1', CURRENT_VERSION: '0.0.1', COMPOSE_PROJECT_DIR: d.project }, /supervisor on/);
    a.equal((await status()).current, '0.0.2', 'the version apply.sh wrote to .env wins over the container env');
    await stopChild(sup.child);

    // No CURRENT_VERSION in .env (or no .env): the container env is the fallback.
    fs.writeFileSync(path.join(d.project, '.env'), 'SERVER_VERSION=0.0.2\n');
    sup = await spawnSupervisor(d.dir, { APPLY_SUPPORTED: '1', CURRENT_VERSION: '0.0.1', COMPOSE_PROJECT_DIR: d.project }, /supervisor on/);
    a.equal((await status()).current, '0.0.1');
    await stopChild(sup.child);

    // Native (APPLY_SUPPORTED=0): nothing writes a project .env there; the unit's env is the only source, even if a
    // stray .env exists at the project path.
    fs.writeFileSync(path.join(d.project, '.env'), 'CURRENT_VERSION=7.7.7\n');
    sup = await spawnSupervisor(d.dir, { APPLY_SUPPORTED: '0', CURRENT_VERSION: '0.4.0', COMPOSE_PROJECT_DIR: d.project }, /supervisor on/);
    a.equal((await status()).current, '0.4.0');
  });

/** A Roll back as the console's tests render it (and the recovery.html test below): running, worked, failed. */
const ROLLBACK = JSON.parse(require('fs').readFileSync(require('path').join(__dirname, '../web/src/test/rollbackStatus.json'), 'utf8'));
/** What a Roll back's /update/status says, whatever the versions: `before` is the version it rolled back from. */
const rollbackShape = (s, before) => ({ keys: Object.keys(s.apply).sort(), phase: s.apply.phase, trigger: s.apply.trigger,
  error: typeof s.apply.error, fromBefore: s.apply.fromVersion === before, toCurrent: s.apply.toVersion === s.current,
  stillBefore: s.current === before });

const V2 = 'SERVER_VERSION=0.0.2\nWEB_VERSION=0.0.2\nCURRENT_VERSION=0.0.2\n';
/** The state after a successful apply 0.0.1 → 0.0.2 (.env bumped, a backup of the old versions + dump) and a
 *  supervisor on it whose rollback check is slow (or hangs). `startOn` is the .env it starts on. */
async function afterAnUpdate(tt, hang = false, startOn = V2, slow = (d) => slowRollbackCheck(d.dir, d.env.PATH, hang)) {
  const fs = require('fs'), path = require('path');
  const d = makeDeploy(startOn);
  armBackup(d, V1, '0.0.2');
  fs.writeFileSync(path.join(d.dir, 'recovery.token'), 'tok123');
  let sup = null;
  tt.after(async () => { await stopChild(sup && sup.child); fs.rmSync(d.dir, { recursive: true, force: true }); });
  const env = { ...d.env, APPLY_SUPPORTED: '1', CURRENT_VERSION: '0.0.1', SERVER_BASE: 'http://127.0.0.1:9', PATH: slow(d) };
  sup = await spawnSupervisor(d.dir, env, /supervisor on/);
  const restart = async () => { await stopChild(sup.child); return (sup = await spawnSupervisor(d.dir, env, /supervisor on/)); };
  const status = async () => sup.status();
  const rollback = () => fetch(`http://127.0.0.1:${sup.port}/update/rollback`, { method: 'POST',
    headers: { 'X-MDMesh-Console': '1', 'X-Recovery-Token': 'tok123' } });
  const finished = () => waitFor(async () => { const x = await status(); return isTerminal(x.apply && x.apply.phase) && x; },
    'rollback to finish', 25000);
  return { d, sup, status, rollback, finished, restart };
}

t.test('the finished run is kept in last-run.json: a restart still shows it, a new run replaces it, and an unfinished '
  + 'or unreadable record, or one from before another version was started by hand, is ignored', { timeout: 40000 }, async (tt) => {
  const fs = require('fs'), path = require('path');
  const { d, status, rollback, finished, restart } = await afterAnUpdate(tt);
  const file = path.join(d.dir, 'last-run.json');
  const older = { phase: 'done', fromVersion: '0.0.1', toVersion: '0.0.2', trigger: 'manual', startedAt: 1, finishedAt: 2, error: null };
  fs.writeFileSync(file, JSON.stringify({ ...older, leftOn: '0.0.2' }));
  await restart();
  a.deepEqual((await status()).apply, older, 'a finished record is restored at start');

  a.equal((await rollback()).status, 202);
  const s = await finished();
  a.equal(s.apply.phase, 'rolled_back');
  a.deepEqual(JSON.parse(fs.readFileSync(file, 'utf8')), { ...s.apply, leftOn: '0.0.1' }, 'the new run replaced it');
  a.ok(!fs.existsSync(file + '.tmp'), 'no temp file left behind');
  await restart();
  a.deepEqual((await status()).apply, s.apply, 'the supervisor self-update.sh recreates still says how the run ended');

  // ./setup.sh (or a restore by hand) started 0.0.3 since: the record no longer says what runs.
  fs.writeFileSync(path.join(d.project, '.env'), 'SERVER_VERSION=0.0.3\nWEB_VERSION=0.0.3\nCURRENT_VERSION=0.0.3\n');
  for (const [text, why] of [[JSON.stringify({ ...s.apply, leftOn: '0.0.1' }), /ignoring .*last-run\.json: not a finished run that left 0\.0\.3 running/],
    ['{"phase":"rolled_b', /ignoring .*last-run\.json: .*JSON/],
    [JSON.stringify({ ...s.apply, phase: 'rollback', finishedAt: null, leftOn: '0.0.3' }), /ignoring .*last-run\.json: not a finished run/]]) {
    fs.writeFileSync(file, text);
    const sup = await restart();
    a.equal((await status()).apply, null, text);
    a.match(sup.log(), why);
  }
});

t.test('the status that says a run finished also says the supervisor may update itself (pending), until self-update.sh '
  + 'has decided', { timeout: 30000 }, async (tt) => {
  const { status, rollback, finished } = await afterAnUpdate(tt, false, V2, (d) => slowBash(d.dir, d.env.PATH, '*/self-update.sh', 'sleep 3'));
  await waitFor(async () => (await status()).checkedAt, 'the startup poll');
  a.equal((await status()).supervisorUpdate, null, 'no pending without a finished run');
  a.equal((await rollback()).status, 202);
  const s = await finished();
  a.deepEqual(s.supervisorUpdate, { state: 'pending' }, 'published with the finished run');
  await waitFor(async () => (await status()).supervisorUpdate === null, 'self-update.sh to decide (no move)', 10000);
});

t.test('rollback resets /update/status current to the version it restored; status.rollback says what Roll back would '
  + 'restore, then null', { timeout: 30000 }, async (tt) => {
  const fs = require('fs'), path = require('path');
  const { d, sup, status, rollback, finished } = await afterAnUpdate(tt);
  const takenAt = fs.statSync(path.join(d.backups, '20260927-120000.sql')).mtimeMs;
  a.equal((await status()).current, '0.0.2');
  const before = await waitFor(async () => (await status()).rollback, 'status.rollback');
  a.deepEqual(before, { to: '0.0.1', from: '0.0.2', takenAt: Math.floor(takenAt / 1000) * 1000 });
  const r = await rollback();
  a.equal(r.status, 202);
  const s = await finished();
  a.equal(s.apply.phase, 'rolled_back', sup.log());
  a.equal(s.current, '0.0.1', 'current follows the rollback');
  a.equal(s.apply.toVersion, '0.0.1', 'the rollback view names the version it restored');
  a.equal(s.apply.trigger, 'rollback', 'the console and /recovery tell a Roll back from an update by its trigger');
  a.deepEqual(rollbackShape(s, '0.0.2'), rollbackShape(ROLLBACK.worked, '0.6.1'), 'web/src/test/rollbackStatus.json "worked"');
  a.match(d.envFile(), /^CURRENT_VERSION=0\.0\.1$/m);
  a.equal(s.rollback, null, 'the backup is used, in the very status that says the rollback finished');

  // Pressed again: refused, with nothing started. That is no failed update: the record stays "rolled back" and
  // `refused` says why.
  const again = await rollback();
  a.equal(again.status, 202);
  const s2 = await waitFor(async () => { const x = await status(); return x.refused && x; }, 'the second Roll back refused', 20000);
  a.deepEqual(s2.apply, s.apply, 'the refused Roll back left the record of the one before: ' + JSON.stringify(s2.apply));
  a.equal(s2.refused.trigger, 'rollback');
  a.match(s2.refused.reason, /^there is no update to roll back/);
  a.equal(s2.rollback, null);
  a.equal(s2.current, '0.0.1');
});

t.test('a Roll back names the version .env runs as it starts, even when the supervisor missed the update (apply.sh '
  + 'run by hand)', { timeout: 30000 }, async (tt) => {
  const fs = require('fs'), path = require('path');
  const { d, sup, status, rollback, finished } = await afterAnUpdate(tt, false, V1);
  a.equal((await status()).current, '0.0.1');
  fs.writeFileSync(path.join(d.project, '.env'), V2);
  a.equal((await rollback()).status, 202);
  const s = await finished();
  a.equal(s.apply.phase, 'rolled_back', sup.log());
  a.deepEqual([s.apply.fromVersion, s.apply.toVersion, s.current], ['0.0.2', '0.0.1', '0.0.1'], JSON.stringify(s.apply));
  a.equal(s.autoSkipped, '0.0.2', 'the version rolled away from is not auto-applied again');
});

t.test('a Roll back refused because the backup no longer applies says so in status.rollback, in the status with the refusal',
  { timeout: 30000 }, async (tt) => {
  const fs = require('fs'), path = require('path');
  const { d, status, rollback } = await afterAnUpdate(tt);
  a.equal((await waitFor(async () => (await status()).rollback, 'status.rollback')).to, '0.0.1');
  // ./setup.sh moved the install on since: the backup no longer undoes what .env names.
  fs.writeFileSync(path.join(d.project, '.env'), 'SERVER_VERSION=0.0.3\nWEB_VERSION=0.0.3\nCURRENT_VERSION=0.0.3\n');
  a.equal((await rollback()).status, 202);
  const s = await waitFor(async () => { const x = await status(); return x.refused && x; }, 'the Roll back refused', 20000);
  a.match(s.refused.reason, /^backup \S+ undoes the update to 0\.0\.2, but \.env now names 0\.0\.3/);
  a.equal(s.rollback, null, 'Roll back is not offered again for a backup it was just refused');
  a.deepEqual(d.calls(), [], 'nothing changed');
});

t.test('a rollback check that hangs is stopped: the run still finishes, and Roll back counts as unavailable',
  { timeout: 40000 }, async (tt) => {
  const { rollback, finished } = await afterAnUpdate(tt, true);
  a.equal((await rollback()).status, 202);
  const s = await finished();
  a.equal(s.apply.phase, 'rolled_back');
  a.equal(s.current, '0.0.1');
  a.equal(s.rollback, null);
});

t.test('rollback.sh restores CURRENT_VERSION from the snapshot (not SERVER_VERSION), and apply.sh snapshots it', () => {
  const fs = require('fs'), path = require('path');
  // A :latest quick-start (SERVER_VERSION=latest, CURRENT_VERSION=0.0.0) applied 0.0.2; rolling back must restore
  // CURRENT_VERSION=0.0.0, not "latest" (which is no version at all and would hide every future update).
  const d = makeDeploy('SERVER_VERSION=latest\nWEB_VERSION=latest\nCURRENT_VERSION=0.0.0\n');
  try {
    let r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_CURL_FAIL: '0' });
    a.equal(r.code, 0, r.all);
    const stamp = fs.readFileSync(path.join(d.backups, 'latest'), 'utf8').trim();
    a.match(fs.readFileSync(path.join(d.backups, stamp + '.env'), 'utf8'), /^CURRENT_VERSION=0\.0\.0$/m, 'apply.sh snapshots CURRENT_VERSION');
    a.match(d.envFile(), /^CURRENT_VERSION=0\.0\.2$/m);
    r = runScript('rollback.sh', [], d.env);
    a.equal(r.code, 0, r.all);
    a.match(d.envFile(), /^CURRENT_VERSION=0\.0\.0$/m);
    a.match(d.envFile(), /^SERVER_VERSION=latest$/m);
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
});

t.test('behind your own proxy, apply.sh and rollback.sh refuse a release before 0.6.0 and change nothing (mode-guard.sh)', () => {
  const fs = require('fs'), path = require('path');
  const proxyEnv = 'SERVER_VERSION=0.6.0\nWEB_VERSION=0.6.0\nCURRENT_VERSION=0.6.0\n'
    + 'COMPOSE_FILE=docker-compose.yml:docker-compose.proxy.yml\n';
  const OLD051 = 'SERVER_VERSION=0.5.1@sha256:aa\nWEB_VERSION=0.5.1@sha256:bb\nCURRENT_VERSION=0.5.1\n';   // a 0.5.1 snapshot
  // apply.sh to 0.5.9: refused before the backup, .env untouched.
  let d = makeDeploy(proxyEnv);
  try {
    const r = runScript('apply.sh', applyArgs('0.5.9'), d.env);
    a.notEqual(r.code, 0, r.all);
    a.match(r.all, /^ERR this install runs behind your own proxy .*came in 0\.6\.0, so it can't go to 0\.5\.9/m);
    a.match(r.all, /^PHASE failed$/m);
    a.ok(!d.calls().some((c) => c.includes('pg_dump') || c.includes(' up ')), 'nothing was backed up or recreated');
    a.equal(d.envFile(), proxyEnv);
    // Its own mode allows 0.6.1, and the same .env without the overlay allows 0.5.9.
    a.equal(runScript('apply.sh', applyArgs('0.6.1'), d.env).code, 0);
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  // The overlay named as a hand edit might (./, a path ending in it, with a comment after it, or quoted) counts the same.
  for (const cf of ['docker-compose.yml:./docker-compose.proxy.yml', '/srv/mdmesh/docker-compose.yml:/srv/mdmesh/docker-compose.proxy.yml',
    'docker-compose.yml:docker-compose.proxy.yml # behind our nginx', '"docker-compose.yml:docker-compose.proxy.yml" # ok',
    'docker-compose.yml:docker-compose.proxy.yml   ', 'docker-compose.yml:docker-compose.domain.yml\nCOMPOSE_FILE=docker-compose.yml:docker-compose.proxy.yml',
    'docker-compose.yml:docker-compose.domain.yml\nexport COMPOSE_FILE=docker-compose.yml:docker-compose.proxy.yml',
    'docker-compose.yml:docker-compose.domain.yml\nCOMPOSE_FILE = docker-compose.yml:docker-compose.proxy.yml',
    'docker-compose.yml:docker-compose.domain.yml\nCOMPOSE_FILE: docker-compose.yml:docker-compose.proxy.yml',
    ' "docker-compose.yml:docker-compose.proxy.yml"']) {
    // (trailing blanks; a later line wins, as compose reads .env; and an "export " before it)
    d = makeDeploy(`SERVER_VERSION=0.6.0\nWEB_VERSION=0.6.0\nCURRENT_VERSION=0.6.0\nCOMPOSE_FILE=${cf}\n`);
    try {
      const r = runScript('apply.sh', applyArgs('0.5.9'), d.env);
      a.notEqual(r.code, 0, cf + ': ' + r.all);
      a.match(r.all, /^ERR this install runs behind your own proxy/m);
    } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  }
  // A last "COMPOSE_FILE=" with no newline after it empties it for compose: not the proxy mode any more.
  d = makeDeploy('SERVER_VERSION=0.6.0\nWEB_VERSION=0.6.0\nCURRENT_VERSION=0.6.0\nCOMPOSE_FILE=docker-compose.yml:docker-compose.proxy.yml\nCOMPOSE_FILE=');
  try {
    const r = runScript('apply.sh', applyArgs('0.5.9'), d.env);
    a.doesNotMatch(r.all, /behind your own proxy/, r.all);
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  // Moved out of the proxy mode with TRUSTED_PROXIES="host" left: an older edge would hand it to Caddy and not start.
  for (const tp of ['"host"', 'host,192.0.2.10']) {
    const envText = `SERVER_VERSION=0.6.0\nWEB_VERSION=0.6.0\nCURRENT_VERSION=0.6.0\nCOMPOSE_FILE=docker-compose.yml:docker-compose.domain.yml\nTRUSTED_PROXIES=${tp}\n`;
    d = makeDeploy(envText);
    try {
      const r = runScript('apply.sh', applyArgs('0.5.9'), d.env);
      a.notEqual(r.code, 0, tp + ': ' + r.all);
      a.match(r.all, /^ERR TRUSTED_PROXIES in \.env still says host .*Set TRUSTED_PROXIES= in \.env/m);
      a.ok(!d.calls().some((c) => c.includes('pg_dump') || c.includes(' up ')), 'nothing was backed up or recreated');
      a.equal(d.envFile(), envText);
      a.equal(runScript('apply.sh', applyArgs('0.6.1'), d.env).code, 0, 'a 0.6.x edge drops host: allowed');
    } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  }
  d = makeDeploy('SERVER_VERSION=0.6.0\nWEB_VERSION=0.6.0\nCURRENT_VERSION=0.6.0\nTRUSTED_PROXIES="host"\n');
  try {
    armBackup(d, OLD051, '0.6.0');
    const r = runScript('rollback.sh', [], d.env);
    a.notEqual(r.code, 0, r.all);
    a.match(r.all, /^ERR TRUSTED_PROXIES in \.env still says host/m);
    a.ok(!d.calls().some((c) => c.includes('psql') || c.includes(' up ')), 'nothing was restored');
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  d = makeDeploy('SERVER_VERSION=0.6.0\nWEB_VERSION=0.6.0\nCURRENT_VERSION=0.6.0\nCOMPOSE_FILE=docker-compose.yml:docker-compose.domain.yml\n');
  try {
    a.equal(runScript('apply.sh', applyArgs('0.5.9'), d.env).code, 0, 'another mode is not held back');
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }

  // rollback.sh to a 0.5.x snapshot: refused before the database is restored; the supervisor's own COMPOSE_FILE counts too.
  for (const [envText, extra] of [[proxyEnv, {}],
    ['SERVER_VERSION=0.6.0\nWEB_VERSION=0.6.0\nCURRENT_VERSION=0.6.0\n', { COMPOSE_FILE: 'docker-compose.yml:docker-compose.proxy.yml' }]]) {
    d = makeDeploy(envText);
    try {
      armBackup(d, OLD051, '0.6.0');
      const r = runScript('rollback.sh', [], { ...d.env, ...extra });
      a.equal(r.code, 75, 'refused, so no failed run:\n' + r.all);
      a.doesNotMatch(r.out, /PHASE/);
      a.match(r.all, /^ERR this install runs behind your own proxy .*can't go to 0\.5\.1/m);
      a.ok(!d.calls().some((c) => c.includes('psql') || c.includes('stop server') || c.includes(' up ')), 'nothing was restored');
      a.equal(d.envFile(), envText);
    } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  }
});

t.test('with AUTO_UPDATE on, a rollback is not undone by auto-applying the release just rolled away from',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 30000 }, async (tt) => {
    const fs = require('fs'), path = require('path');
    const d = makeDeploy('SERVER_VERSION=0.0.2\nWEB_VERSION=0.0.2\nCURRENT_VERSION=0.0.2\n');
    armBackup(d, V1, '0.0.2');
    fs.writeFileSync(path.join(d.dir, 'recovery.token'), 'tok123');
    let gh = null, sup = null;
    tt.after(async () => { await stopChild(sup && sup.child); if (gh) await gh.close(); fs.rmSync(d.dir, { recursive: true, force: true }); });
    gh = await fakeGitHub(d.dir, { version: '0.0.2' }); // the signed 0.0.2 release is the latest on the channel
    sup = await spawnSupervisor(d.dir, { ...d.env, ...gh.env, APPLY_SUPPORTED: '1', AUTO_UPDATE: '1', CURRENT_VERSION: '0.0.1',
      SERVER_BASE: 'http://127.0.0.1:9' }, /supervisor on/, ['--require', gh.preload]);
    const status = async () => sup.status();
    const before = await waitFor(async () => { const x = await status(); return x.checkedAt && x; }, 'the startup poll');
    a.equal(before.verified, true, sup.log());
    a.equal(before.updateAvailable, false, 'running 0.0.2 already');

    const r = await fetch(`http://127.0.0.1:${sup.port}/update/rollback`, { method: 'POST',
      headers: { 'X-MDMesh-Console': '1', 'X-Recovery-Token': 'tok123' } });
    a.equal(r.status, 202);
    // The rollback ends with a poll that sees 0.0.2 as an update again. setStatus stamps checkedAt and starts any
    // auto-apply synchronously, so once checkedAt has moved on, the decision has been made: it must stay offered only.
    const after = await waitFor(async () => { const x = await status(); return x.checkedAt > before.checkedAt && x; },
      'the post-rollback poll', 20000);
    a.equal(after.apply.trigger, 'rollback', 'no apply started after the rollback:\n' + sup.log());
    a.equal(after.apply.phase, 'rolled_back');
    a.equal(after.current, '0.0.1');
    a.equal(after.updateAvailable, true, '0.0.2 is still offered for a manual Update');
    a.equal(after.autoSkipped, '0.0.2');
    a.equal(JSON.parse(fs.readFileSync(path.join(d.dir, 'auto.json'), 'utf8')).skipVersion, '0.0.2', 'the skip survives a restart');
    a.ok(!d.calls().some((c) => c.includes('pg_dump')), 'apply.sh never ran');
  });

// --- Restore safety (apply.sh rollback path + rollback.sh). The DB restore must run with the server STOPPED (it held
// connections and raced the restore for locks), with psql -v ON_ERROR_STOP=1 in one transaction (a failed restore used
// to exit 0), and a failed restore must fail the script loudly, leaving the server stopped rather than running the
// old version on the un-restored database. ---
const idx = (calls, re) => calls.findIndex((c) => re.test(c));
const PSQL_RE = /compose exec -T postgres psql .*-c BEGIN /; // the restore itself

function rollbackDeploy() {
  const d = makeDeploy('SERVER_VERSION=0.0.2\nWEB_VERSION=0.0.2\nCURRENT_VERSION=0.0.2\n');
  // Like a real pg_dump: its preamble resets lock_timeout to 0 (which would undo a bound set before it).
  armBackup(d, V1, '0.0.2', '-- dump\nSET lock_timeout = 0;\nSELECT 1;\n-- PostgreSQL database dump complete\n');
  return d;
}

function assertSafeRestoreOrder(calls, all) {
  const stop = idx(calls, /^compose stop server$/), psql = idx(calls, PSQL_RE), up = calls.findLastIndex((c) => /^compose up -d --no-deps server caddy$/.test(c));
  a.ok(stop >= 0, 'the server is stopped before the restore:\n' + calls.join('\n') + '\n' + all);
  a.ok(psql > stop, 'psql runs after the server stopped:\n' + calls.join('\n'));
  // Ending the other sessions and the restore are ONE psql session and ONE transaction (no gap for a new lock to slip
  // in), with a bounded lock_timeout set first: -c BEGIN, -c SET, -c terminate, -c the schema reset, then -f - (the
  // dump, then the COMMIT), in that order. The reset drops public with everything in it (an object the update added can't block the restore) and
  // makes it again with the owner and grants it had; in the same transaction, so a failed restore undoes it too.
  a.equal(calls.filter((c) => /compose exec -T postgres psql /.test(c)).length, 1, 'a single psql call:\n' + calls.join('\n'));
  a.match(calls[psql], /-c BEGIN -c SET lock_timeout = '60s' -c DO \$restore\$.*count\(pg_terminate_backend\(pid\)\).*datname = current_database\(\) AND pid <> pg_backend_pid\(\).*RAISE NOTICE 'ended % other session\(s\)'.*\$restore\$ -c DO \$reset\$ .*SELECT nspowner::regrole, nspacl INTO o, a FROM pg_namespace WHERE nspname = 'public'; DROP SCHEMA public CASCADE; EXECUTE format\('CREATE SCHEMA public AUTHORIZATION %s', o\); .*aclexplode\(a\).*GRANT %s ON SCHEMA public TO %s.*\$reset\$ -f -$/);
  // Result rows (the dump's ~50 setval()s) go nowhere; errors and notices (stderr) still reach restore.log.
  a.match(calls[psql], / -o \/dev\/null /);
  a.ok(up > psql, 'the old server starts only after the restore:\n' + calls.join('\n'));
  a.match(calls[psql], /-v ON_ERROR_STOP=1/);
  // Not --single-transaction: it commits whatever input arrived, and after the reset a cut-off stream is an empty database.
  a.doesNotMatch(calls[psql], /--single-transaction/);
}

t.test('rollback.sh: stop server → restore (ON_ERROR_STOP, one transaction) → start → health', () => {
  const fs = require('fs');
  const d = rollbackDeploy();
  try {
    const r = runScript('rollback.sh', [], d.env);
    a.equal(r.code, 0, r.all);
    assertSafeRestoreOrder(d.calls(), r.all);
    a.equal(fs.readFileSync(d.log + '.stdin', 'utf8'), "-- dump\nSET lock_timeout = '60s';\nSELECT 1;\n-- PostgreSQL database dump complete\nCOMMIT;\n",
      "the dump is fed to psql, with its own SET lock_timeout = 0 rewritten to the bound, then the COMMIT");
    a.match(r.out, /PHASE rolled_back/);
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
});

t.test('rollback.sh: a failed restore exits non-zero, says what state the stack is in and how to recover, and leaves the '
  + 'server stopped', () => {
  const fs = require('fs'), path = require('path');
  const d = rollbackDeploy();
  try {
    const r = runScript('rollback.sh', [], { ...d.env, STUB_PSQL_FAIL: '1' });
    a.notEqual(r.code, 0, r.all);
    a.match(r.out, /PHASE failed/);
    a.doesNotMatch(r.out, /PHASE rolled_back/);
    // The psql text goes to the log (a plain line) and restore.log; the ERR line, which reaches the public
    // /update/status, only points at the file.
    a.match(r.err, /^ERR database restore failed: see \/.*\/20260927-120000\.restore\.log$/m, 'a generic ERR');
    a.match(r.err, /^psql: .*relation "x" does not exist/m, 'the psql error is in the log');
    a.doesNotMatch(r.err.split('\n').filter((l) => l.startsWith('ERR ')).join('\n'), /relation/, 'no psql text on an ERR line');
    a.match(r.err, /^ERR .*server is stopped/mi, 'the state is spelled out');
    a.match(r.err, /^ERR .*Roll back again/m, 'how to recover is spelled out');
    const calls = d.calls();
    a.equal(calls.slice(idx(calls, PSQL_RE) + 1).filter((c) => /^compose up /.test(c)).length, 0,
      'the old server is not started on the un-restored database:\n' + calls.join('\n'));
    a.ok(fs.existsSync(path.join(d.backups, '20260927-120000.restore.log')), 'the full psql output is kept');
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
});

t.test('rollback.sh: a backup cut short is never committed: the stream ends with a RAISE instead of COMMIT, the restore '
  + 'fails and the server stays stopped', () => {
  const fs = require('fs'), path = require('path');
  for (const dump of ['-- dump\nSET lock_timeout = 0;\nSELECT 1;\n', '']) {
    const d = rollbackDeploy();
    try {
      fs.writeFileSync(path.join(d.backups, '20260927-120000.sql'), dump || '-- dump\n');
      const r = runScript('rollback.sh', [], d.env);
      a.notEqual(r.code, 0, r.all);
      a.match(r.out, /PHASE failed/);
      const stdin = fs.readFileSync(d.log + '.stdin', 'utf8').trimEnd().split('\n');
      a.match(stdin[stdin.length - 1], /^DO \$x\$ BEGIN RAISE EXCEPTION 'the backup is incomplete \(it does not end like a pg_dump\)'; END \$x\$;$/);
      a.ok(!stdin.includes('COMMIT;'), stdin.join('\n'));
      const calls = d.calls();
      a.equal(calls.slice(idx(calls, PSQL_RE) + 1).filter((c) => /^compose up /.test(c)).length, 0, calls.join('\n'));
      a.match(d.envFile(), /^CURRENT_VERSION=0\.0\.2$/m, '.env still names the running version');
    } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  }
});

t.test('rollback.sh: if the server cannot be stopped, nothing is restored and the script fails loudly', () => {
  const fs = require('fs');
  const d = rollbackDeploy();
  try {
    const r = runScript('rollback.sh', [], { ...d.env, STUB_FAIL_RE: '^compose stop server$' });
    a.notEqual(r.code, 0, r.all);
    a.match(r.out, /PHASE failed/);
    a.match(r.err, /^ERR .*could not stop the server/m);
    a.equal(idx(d.calls(), PSQL_RE), -1, 'no restore against a running server');
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
});

t.test('rollback.sh: restore ok but the old server does not start or stay healthy → non-zero, failed, and says so', () => {
  const fs = require('fs');
  let d = rollbackDeploy();
  try {
    let r = runScript('rollback.sh', [], { ...d.env, STUB_FAIL_RE: '^compose up ' });
    a.notEqual(r.code, 0, r.all);
    a.match(r.out, /PHASE failed/);
    a.match(r.err, /^ERR .*could not start/m);
    fs.rmSync(d.dir, { recursive: true, force: true });
    d = rollbackDeploy();
    r = runScript('rollback.sh', [], { ...d.env, STUB_CURL_FAIL: '1', HEALTH_TIMEOUT: '0' });
    a.notEqual(r.code, 0, r.all);
    a.match(r.out, /PHASE failed/);
    a.match(r.err, /^ERR still unhealthy/m);
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
});

t.test('HEALTH_TIMEOUT: .env wins over the supervisor environment, and an unusable value is ignored', () => {
  const fs = require('fs'), path = require('path');
  const timeoutWith = (envLine, envVar) => {
    const d = rollbackDeploy();
    try {
      if (envLine !== null) fs.appendFileSync(path.join(d.project, '.env'), envLine + '\n');
      const env = { ...d.env, STUB_CURL_FAIL: '1' };
      if (envVar === null) delete env.HEALTH_TIMEOUT; else env.HEALTH_TIMEOUT = envVar;
      const r = runScript('rollback.sh', [], env);
      const m = /still unhealthy after the rollback \((\d+)s\)/.exec(r.err);
      a.ok(m, r.all);
      return { seconds: Number(m[1]), err: r.err };
    } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  };
  // Set in .env (an existing install adds a line): used even when the container's environment says otherwise.
  a.equal(timeoutWith('HEALTH_TIMEOUT=0', '600').seconds, 0);
  a.equal(timeoutWith('HEALTH_TIMEOUT="0"\r', '600').seconds, 0, 'quotes and a CR are tolerated');
  // Not in .env: the environment (compose passes it through).
  a.equal(timeoutWith(null, '0').seconds, 0);
  // Not a whole number: said, and the next source is used.
  const bad = timeoutWith('HEALTH_TIMEOUT=ten', '0');
  a.equal(bad.seconds, 0);
  a.match(bad.err, /HEALTH_TIMEOUT=ten is not a whole number of seconds, at least 0; ignored/);
});

/** What the scripts' health_timeout() answers for this .env text and environment (the real 30 s floor unless set). */
function resolveHealthTimeout(script, envText, extraEnv) {
  const fs = require('fs'), os = require('os'), path = require('path');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'sup-ht-'));
  try {
    const envFile = path.join(dir, '.env');
    fs.writeFileSync(envFile, envText);
    const src = fs.readFileSync(path.join(__dirname, script), 'utf8');
    const fn = /health_timeout\(\) \{[\s\S]*?\n\}\n/.exec(src)[0];
    const env = { PATH: process.env.PATH, ...extraEnv };
    const guard = JSON.stringify(path.join(__dirname, 'mode-guard.sh'));
    const r = cp.spawnSync('bash', ['-c', `. ${guard}\nENV_FILE=${JSON.stringify(envFile)}\n${fn}health_timeout`], { env, encoding: 'utf8' });
    return { value: r.stdout.trim(), err: r.stderr };
  } finally { fs.rmSync(dir, { recursive: true, force: true }); }
}

t.test('HEALTH_TIMEOUT: 180 by default; below 30 (0 included, not "no limit") is refused like any bad value', () => {
  for (const script of ['updater.sh']) {
    a.equal(resolveHealthTimeout(script, '', {}).value, '180', script);
    a.equal(resolveHealthTimeout(script, 'HEALTH_TIMEOUT=900\n', { HEALTH_TIMEOUT: '180' }).value, '900', script);
    a.equal(resolveHealthTimeout(script, 'HEALTH_TIMEOUT=30\n', {}).value, '30', script);
    // Read as docker compose reads .env: an inline comment after whitespace is not part of the value, quoted or not
    a.equal(resolveHealthTimeout(script, 'HEALTH_TIMEOUT=900 # slow database update\n', {}).value, '900', script);
    a.equal(resolveHealthTimeout(script, 'HEALTH_TIMEOUT=900\t#slow\r\n', {}).value, '900', script);
    a.equal(resolveHealthTimeout(script, 'HEALTH_TIMEOUT="900" # slow\n', {}).value, '900', script);
    a.equal(resolveHealthTimeout(script, "HEALTH_TIMEOUT='600' # slow\n", {}).value, '600', script);
    a.equal(resolveHealthTimeout(script, 'HEALTH_TIMEOUT=900#slow\n', { HEALTH_TIMEOUT: '240' }).value, '240',
      `${script}: no whitespace before # (compose keeps it in the value): not a number`);
    a.equal(resolveHealthTimeout(script, '# HEALTH_TIMEOUT=900\n', {}).value, '180', `${script}: a commented-out line`);
    // The other forms compose reads (supervisor/mode-guard.sh's _mode_env): "export ", blanks around =, KEY: v, the last line.
    a.equal(resolveHealthTimeout(script, 'export HEALTH_TIMEOUT=900\n', {}).value, '900', `${script}: export`);
    a.equal(resolveHealthTimeout(script, '  HEALTH_TIMEOUT = 900\n', {}).value, '900', `${script}: blanks`);
    a.equal(resolveHealthTimeout(script, 'HEALTH_TIMEOUT: 900\n', {}).value, '900', `${script}: KEY: v`);
    a.equal(resolveHealthTimeout(script, 'HEALTH_TIMEOUT=900\nHEALTH_TIMEOUT=', {}).value, '180',
      `${script}: a last empty line with no newline after it`);
    for (const low of ['0', '29']) {
      const r = resolveHealthTimeout(script, `HEALTH_TIMEOUT=${low}\n`, { HEALTH_TIMEOUT: '240' });
      a.equal(r.value, '240', `${script}: ${low} falls through to the environment`);
      a.match(r.err, new RegExp(`HEALTH_TIMEOUT=${low} is not a whole number of seconds, at least 30; ignored`));
      a.equal(resolveHealthTimeout(script, `HEALTH_TIMEOUT=${low}\n`, {}).value, '180', `${script}: then the default`);
    }
  }
});

t.test('apply.sh: a failed health check rolls back with the same safe restore; a failed restore fails the apply loudly', () => {
  const fs = require('fs');
  let d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
  try {
    let r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_CURL_FAIL: '1', HEALTH_TIMEOUT: '0' });
    a.equal(r.code, 1, r.all);
    // The first recreate is the new version's; the rollback's stop → restore → start follows it.
    const calls = d.calls(), firstUp = idx(calls, /^compose up /);
    assertSafeRestoreOrder(calls.slice(firstUp + 1), r.all);
    a.match(r.out, /PHASE rollback/);
    a.match(r.out, /PHASE failed/, 'still unhealthy after the rollback (curl stub always fails)');
    a.match(d.envFile(), /^CURRENT_VERSION=0\.0\.1$/m);
    fs.rmSync(d.dir, { recursive: true, force: true });

    d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
    r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_CURL_FAIL: '1', HEALTH_TIMEOUT: '0', STUB_PSQL_FAIL: '1' });
    a.equal(r.code, 1, r.all);
    a.match(r.out, /PHASE failed/);
    a.doesNotMatch(r.out, /PHASE rolled_back/);
    a.match(r.err, /^ERR database restore failed: see \/.*\.restore\.log$/m);
    a.match(r.err, /^psql: .*relation "x" does not exist/m);
    a.match(r.err, /^ERR .*server is stopped/mi);
    const c2 = d.calls();
    a.equal(c2.slice(idx(c2, PSQL_RE) + 1).filter((c) => /^compose up /.test(c)).length, 0, 'server left stopped:\n' + c2.join('\n'));
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
});

t.test('apply.sh and rollback.sh: healthy means the edge stays up too; an edge the new release cannot start is rolled back', () => {
  const fs = require('fs');
  const base = 'SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n';
  // The new web image's edge doesn't start (a site.d rule it refuses, say), the old one does: rolled back, and the reason
  // names the edge and where to look.
  for (const edge of ['restarting', 'flapping', 'gone']) {
    const d = makeDeploy(base);
    try {
      const r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_EDGE: edge, STUB_EDGE_BAD_WEB: '0.0.2' });
      a.equal(r.code, 1, edge + ': ' + r.all);
      a.match(r.err, /^ERR the edge \(caddy\) did not stay up.*docker compose logs caddy/m, edge);
      a.match(r.out, /PHASE rollback/);
      a.match(r.out, /PHASE rolled_back/, edge + ': the old edge starts: ' + r.all);
      const calls = d.calls();
      assertSafeRestoreOrder(calls.slice(idx(calls, /^compose up /) + 1), r.all);
      a.match(d.envFile(), /^WEB_VERSION=0\.0\.1$/m);
    } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  }
  // An edge that stays up is healthy: the update is done (and the server's health alone is not enough: above).
  let d = makeDeploy(base);
  try {
    const r = runScript('apply.sh', applyArgs('0.0.2'), d.env);
    a.equal(r.code, 0, r.all);
    a.match(r.out, /PHASE done/);
    a.ok(d.calls().some((c) => c === 'compose ps -a -q caddy'), 'the edge was looked at');
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  // rollback.sh: an edge that doesn't stay up after the rollback fails it, saying so.
  d = makeDeploy('SERVER_VERSION=0.0.2\nWEB_VERSION=0.0.2\nCURRENT_VERSION=0.0.2\n');
  try {
    armBackup(d, base, '0.0.2');
    const r = runScript('rollback.sh', [], { ...d.env, STUB_EDGE: 'restarting' });
    a.notEqual(r.code, 0, r.all);
    a.match(r.err, /^ERR the edge \(caddy\) did not stay up/m);
    a.match(r.out, /PHASE failed/);
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
});

t.test('apply.sh: healthy means the server still answers after the edge settles', () => {
  const fs = require('fs');
  const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
  try {
    const r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_CURL_OK_TIMES: '1', HEALTH_TIMEOUT: '5', HEALTH_RETRY_WAIT: '0' });
    a.notEqual(r.code, 0, r.all);
    a.match(r.err, /^ERR the server stopped answering /m);
    a.match(r.out, /PHASE rollback/);
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  // An edge that stops after it looked steady, while the server is rechecked: not healthy.
  const d3 = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
  try {
    const r = runScript('apply.sh', applyArgs('0.0.2'), { ...d3.env, STUB_EDGE: 'dies-late', HEALTH_RETRY_WAIT: '0' });
    a.notEqual(r.code, 0, r.all);
    a.match(r.err, /^ERR the edge \(caddy\) did not stay up \(exited /m);
    a.doesNotMatch(r.out, /PHASE done/);
  } finally { fs.rmSync(d3.dir, { recursive: true, force: true }); }
  // One slow answer in that recheck (the next one fine) is no failure: the update is done.
  const d2 = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
  try {
    const r = runScript('apply.sh', applyArgs('0.0.2'), { ...d2.env, STUB_CURL_FAIL_AT: '2', HEALTH_TIMEOUT: '5', HEALTH_RETRY_WAIT: '0' });
    a.equal(r.code, 0, r.all);
    a.match(r.out, /PHASE done/);
  } finally { fs.rmSync(d2.dir, { recursive: true, force: true }); }
});

t.test('apply.sh: a failed pull changes nothing: no .env write, no stop, no restore, no downtime', () => {
  const fs = require('fs');
  const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
  try {
    const r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_FAIL_RE: '^compose pull ' });
    a.equal(r.code, 1, r.all);
    a.match(r.out, /PHASE rolled_back/);
    // --quiet drops the per-layer progress (most of the log in the live rehearsal); errors still print.
    a.ok(d.calls().includes('compose pull --quiet server caddy'), d.calls().join('\n'));
    a.match(r.err, /stub: forced failure: compose pull --quiet server caddy/, 'the pull error output is kept');
    a.match(r.err, /^ERR image pull failed \(above\); nothing was changed$/m, 'no time-limit advice for a pull that failed');
    const calls = d.calls();
    a.equal(idx(calls, /^compose stop /), -1, calls.join('\n'));
    a.equal(idx(calls, PSQL_RE), -1, calls.join('\n'));
    a.equal(d.envFile(), 'SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n', '.env was never written');
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
});

// --- B1: the auto-apply skip is persisted in auto.json {auto, skipVersion}, set by ANY failed apply and by a rollback,
// exact-match only (a newer release still auto-applies), and shown as autoSkipped in /update/status. ---
t.test('auto.json {auto:true, skipVersion} blocks exactly that release across a restart; a newer one still auto-applies',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 40000 }, async (tt) => {
    const fs = require('fs'), path = require('path');
    const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
    fs.writeFileSync(path.join(d.dir, 'auto.json'), JSON.stringify({ auto: true, skipVersion: '0.0.2' }));
    let gh = null, sup = null;
    tt.after(async () => { await stopChild(sup && sup.child); if (gh) await gh.close(); fs.rmSync(d.dir, { recursive: true, force: true }); });
    const status = async () => sup.status();

    gh = await fakeGitHub(d.dir, { version: '0.0.2' });
    sup = await spawnSupervisor(d.dir, { ...d.env, ...gh.env, APPLY_SUPPORTED: '1', AUTO_UPDATE: '1', SERVER_BASE: 'http://127.0.0.1:9' },
      /supervisor on/, ['--require', gh.preload]);
    // setStatus (which is where an auto-apply starts, synchronously) stamps checkedAt: once it is set, the decision is made.
    const s = await waitFor(async () => { const x = await status(); return x.checkedAt && x; }, 'the startup poll');
    a.equal(s.verified, true, sup.log());
    a.equal(s.updateAvailable, true);
    a.equal(s.apply, null, 'the skipped release was not auto-applied:\n' + sup.log());
    a.equal(s.autoSkipped, '0.0.2');
    a.equal(s.auto, true);
    a.deepEqual(d.calls(), [], 'apply.sh never ran');
    await stopChild(sup.child);
    await gh.close();

    gh = await fakeGitHub(d.dir, { version: '0.0.3' });
    sup = await spawnSupervisor(d.dir, { ...d.env, ...gh.env, APPLY_SUPPORTED: '1', AUTO_UPDATE: '1', SERVER_BASE: 'http://127.0.0.1:9' },
      /supervisor on/, ['--require', gh.preload]);
    const s3 = await waitFor(async () => { const x = await status(); return x.apply && isTerminal(x.apply.phase) && x; }, 'the auto-apply of 0.0.3', 20000);
    a.equal(s3.apply.trigger, 'auto');
    a.equal(s3.apply.toVersion, '0.0.3');
    a.equal(s3.apply.phase, 'done', sup.log());
  });

t.test('a failed MANUAL apply also blocks auto-apply of that release, persisted in auto.json and shown in /update/status',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 40000 }, async (tt) => {
    const fs = require('fs'), path = require('path');
    const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
    let gh = null, sup = null, authz = null;
    tt.after(async () => {
      await stopChild(sup && sup.child); if (gh) await gh.close(); if (authz) await authz.close();
      fs.rmSync(d.dir, { recursive: true, force: true });
    });
    gh = await fakeGitHub(d.dir, { version: '0.0.2' });
    authz = await fakeAuthz();
    const env = { ...d.env, ...gh.env, APPLY_SUPPORTED: '1', AUTO_UPDATE: '0', SERVER_BASE: authz.base, STUB_FAIL_RE: '^compose pull ' };
    sup = await spawnSupervisor(d.dir, env, /supervisor on/, ['--require', gh.preload]);
    const status = async () => sup.status();
    await waitFor(async () => (await status()).verified, 'the startup poll');

    const r = await fetch(`http://127.0.0.1:${sup.port}/update/apply`, { method: 'POST', headers: ADMIN });
    a.equal(r.status, 202, await r.text());
    const s = await waitFor(async () => { const x = await status(); return x.apply && isTerminal(x.apply.phase) && x; }, 'the apply to fail', 20000);
    a.equal(s.apply.phase, 'rolled_back', sup.log());
    a.equal(s.autoSkipped, '0.0.2');
    a.deepEqual(JSON.parse(fs.readFileSync(path.join(d.dir, 'auto.json'), 'utf8')), { auto: false, skipVersion: '0.0.2' });

    // Turning unattended on does not retry it.
    const t0 = (await status()).checkedAt;
    const on = await fetch(`http://127.0.0.1:${sup.port}/update/auto`, { method: 'POST', headers: ADMIN, body: JSON.stringify({ auto: true }) });
    a.equal(on.status, 200);
    a.equal((await status()).apply.trigger, 'manual', 'turning auto on did not start an apply:\n' + sup.log());
    a.deepEqual(JSON.parse(fs.readFileSync(path.join(d.dir, 'auto.json'), 'utf8')), { auto: true, skipVersion: '0.0.2' });
    a.ok(t0);

    // Nor does a restart (the skip is on disk, not in memory).
    await stopChild(sup.child);
    sup = await spawnSupervisor(d.dir, env, /supervisor on/, ['--require', gh.preload]);
    const s2 = await waitFor(async () => { const x = await status(); return x.checkedAt && x; }, 'the startup poll after restart');
    a.equal(s2.auto, true);
    a.equal(s2.updateAvailable, true);
    a.equal(s2.apply.trigger, 'manual', 'no auto-apply after the restart, and the failed run is still shown:\n' + sup.log());
    a.equal(s2.apply.phase, 'rolled_back');
    a.equal(s2.autoSkipped, '0.0.2');
  });

t.test('a pull that never ends fails the update within its limit, and Roll back answers again',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 40000 }, async (tt) => {
    const fs = require('fs');
    const d = makeDeploy(V1);
    let gh = null, sup = null, authz = null;
    tt.after(async () => {
      await stopChild(sup && sup.child); if (gh) await gh.close(); if (authz) await authz.close();
      fs.rmSync(d.dir, { recursive: true, force: true });
    });
    gh = await fakeGitHub(d.dir, { version: '0.0.2' });
    authz = await fakeAuthz();
    sup = await spawnSupervisor(d.dir, { ...d.env, ...gh.env, APPLY_SUPPORTED: '1', AUTO_UPDATE: '0', SERVER_BASE: authz.base,
      STUB_HANG_RE: '^compose pull ', UPD_PULL_LIMIT: '2' }, /supervisor on/, ['--require', gh.preload]);
    const status = async () => sup.status();
    await waitFor(async () => (await status()).verified, 'the startup poll');

    const r = await fetch(`http://127.0.0.1:${sup.port}/update/apply`, { method: 'POST', headers: ADMIN });
    a.equal(r.status, 202, await r.text());
    const s = await waitFor(async () => { const x = await status(); return x.apply && isTerminal(x.apply.phase) && x; }, 'the apply to end', 20000);
    a.equal(s.apply.phase, 'rolled_back', sup.log());
    a.match(s.apply.error, /^the new images did not finish downloading within 2s\. Nothing was changed\. .*\(docker pull \S+@sha256:\S+; docker pull \S+@sha256:\S+\), then Update again\.$/);
    a.equal(d.envFile(), V1, '.env was never written');

    // Roll back starts (no 409), and its refusal is rollback.sh's own reason, not the update lock: the timed-out pull
    // left no process holding it.
    const rb = await fetch(`http://127.0.0.1:${sup.port}/update/rollback`, { method: 'POST', headers: ADMIN });
    a.equal(rb.status, 202, await rb.text());
    const s2 = await waitFor(async () => { const x = await status(); return x.refused && x; }, 'the Roll back to be refused', 20000);
    a.match(s2.refused.reason, /^there is no update to roll back/, sup.log());
  });

// --- M1: /update/status is current as soon as an apply/rollback ends, even if the follow-up poll fails; and a second
// Update of the version just applied is refused (it would overwrite /backups/latest with a dump of the NEW database). ---
t.test('after an apply, status shows the new current even when the next poll fails, and a repeat Update is refused',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 40000 }, async (tt) => {
    const fs = require('fs'), path = require('path');
    const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
    let gh = null, sup = null, authz = null;
    tt.after(async () => {
      await stopChild(sup && sup.child); if (gh) await gh.close(); if (authz) await authz.close();
      fs.rmSync(d.dir, { recursive: true, force: true });
    });
    gh = await fakeGitHub(d.dir, { version: '0.0.2', failAfter: 1 }); // the post-apply poll gets a 500
    authz = await fakeAuthz();
    sup = await spawnSupervisor(d.dir, { ...d.env, ...gh.env, APPLY_SUPPORTED: '1', AUTO_UPDATE: '0', SERVER_BASE: authz.base },
      /supervisor on/, ['--require', gh.preload]);
    const status = async () => sup.status();
    const before = await waitFor(async () => { const x = await status(); return x.checkedAt && x; }, 'the startup poll');
    a.equal(before.updateAvailable, true, sup.log());

    const r = await fetch(`http://127.0.0.1:${sup.port}/update/apply`, { method: 'POST', headers: ADMIN });
    a.equal(r.status, 202);
    const s = await waitFor(async () => { const x = await status(); return x.checkedAt > before.checkedAt && x; }, 'the post-apply poll', 20000);
    a.equal(s.apply.phase, 'done', sup.log());
    a.match(String(s.error), /github 500/, 'the follow-up poll failed');
    a.equal(s.current, '0.0.2', 'current is the applied version even though the poll failed');
    a.equal(s.updateAvailable, false, 'the applied release is no longer offered');

    // What apply.sh backs up, not self-update.sh's record (supervisor-update.json, written through a .tmp), which the
    // post-apply poll's self-update.sh may still be writing in /backups.
    const backupFiles = () => fs.readdirSync(d.backups).filter((f) => !f.startsWith('supervisor-update.')).sort();
    const backups = backupFiles();
    a.ok(backups.includes('latest'), backups.join(' '));
    const again = await fetch(`http://127.0.0.1:${sup.port}/update/apply`, { method: 'POST', headers: ADMIN });
    a.equal(again.status, 400, 'a second Update of the running version is refused');
    a.deepEqual(await again.json(), { error: 'already running 0.0.2' }, 'and says why');
    a.deepEqual(backupFiles(), backups, 'no second backup overwrote /backups/latest');
  });

// --- M9: .env switches to the backup's versions only after a good restore. Until then it keeps naming the version that
// is running (or was, if the server was stopped), which is the one the database belongs to: a later `docker compose up`
// must never pair the old images with the new version's database. ---
t.test('rollback.sh: when the stop or the restore fails, .env still names the running version, and success switches it', () => {
  const fs = require('fs');
  for (const knob of [{ STUB_FAIL_RE: '^compose stop server$' }, { STUB_PSQL_FAIL: '1' }]) {
    const d = rollbackDeploy();
    try {
      const r = runScript('rollback.sh', [], { ...d.env, ...knob });
      a.notEqual(r.code, 0, r.all);
      a.match(d.envFile(), /^SERVER_VERSION=0\.0\.2$/m, JSON.stringify(knob));
      a.match(d.envFile(), /^CURRENT_VERSION=0\.0\.2$/m, JSON.stringify(knob));
      a.match(r.err, /^ERR .*\.env still names 0\.0\.2/m, 'the ERR says which version .env names');
    } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  }
  const d = rollbackDeploy();
  try {
    const r = runScript('rollback.sh', [], d.env);
    a.equal(r.code, 0, r.all);
    a.match(d.envFile(), /^SERVER_VERSION=0\.0\.1$/m);
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
});

t.test('apply.sh: if the rollback cannot stop the new server, .env names the new version, which may still be running', () => {
  const fs = require('fs');
  for (const knob of [{ STUB_FAIL_RE: '^compose stop server$' }, { STUB_PSQL_FAIL: '1' }]) {
    const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
    try {
      const r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_CURL_FAIL: '1', HEALTH_TIMEOUT: '0', ...knob });
      a.equal(r.code, 1, r.all);
      a.match(r.out, /PHASE failed/);
      a.match(d.envFile(), /^SERVER_VERSION=0\.0\.2@sha256:a{64}$/m, JSON.stringify(knob) + '\n' + r.all);
      a.match(d.envFile(), /^WEB_VERSION=0\.0\.2@sha256:b{64}$/m);
      a.match(d.envFile(), /^CURRENT_VERSION=0\.0\.2$/m);
      a.match(r.err, /^ERR .*\.env still names 0\.0\.2/m);
      // After a failed recreate the new server may or may not be up: the message must not claim it is running.
      if (knob.STUB_FAIL_RE) a.match(r.err, /^ERR could not stop the server.*which may still be running/m);
    } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  }
});

// --- M2: the dump sets lock_timeout = 0, so one leftover session holding a lock would hang the restore forever. ---
t.test('rollback.sh: if the other database sessions cannot be ended, the restore (same session) fails loudly', () => {
  const fs = require('fs');
  const d = rollbackDeploy();
  try {
    const r = runScript('rollback.sh', [], { ...d.env, STUB_FAIL_RE: 'pg_terminate_backend' });
    a.notEqual(r.code, 0, r.all);
    a.match(r.out, /PHASE failed/);
    a.match(r.err, /^ERR .*server is stopped/m);
    a.equal(d.calls().filter((c) => /^compose up /.test(c)).length, 0, 'the old server is not started');
    a.match(d.envFile(), /^CURRENT_VERSION=0\.0\.2$/m);
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
});

t.test('a failed restore reaches /update/status as a pointer to restore.log; the psql text stays in the supervisor log',
  { timeout: 30000 }, async (tt) => {
    const fs = require('fs'), path = require('path');
    const d = rollbackDeploy();
    fs.writeFileSync(path.join(d.dir, 'recovery.token'), 'tok123');
    let sup = null;
    tt.after(async () => { await stopChild(sup && sup.child); fs.rmSync(d.dir, { recursive: true, force: true }); });
    sup = await spawnSupervisor(d.dir, { ...d.env, APPLY_SUPPORTED: '1', STUB_PSQL_FAIL: '1', SERVER_BASE: 'http://127.0.0.1:9' }, /supervisor on/);
    const status = async () => sup.status();
    const r = await fetch(`http://127.0.0.1:${sup.port}/update/rollback`, { method: 'POST',
      headers: { 'X-MDMesh-Console': '1', 'X-Recovery-Token': 'tok123' } });
    a.equal(r.status, 202);
    const s = await waitFor(async () => { const x = await status(); return x.apply && isTerminal(x.apply.phase) && x; }, 'the rollback', 20000);
    a.equal(s.apply.phase, 'failed');
    a.equal(s.apply.trigger, 'rollback', 'a failed Roll back, not a failed update');
    a.deepEqual(rollbackShape(s, '0.0.2'), rollbackShape(ROLLBACK.failed, '0.6.1'), 'web/src/test/rollbackStatus.json "failed"');
    a.equal(s.apply.error.replaceAll(d.backups, '/backups').replaceAll('0.0.2', '0.6.1'), ROLLBACK.failed.apply.error,
      'web/src/test/rollbackStatus.json "failed", the error text included');
    a.doesNotMatch(s.apply.error, /relation/, 'no psql output in the public status');
    a.match(sup.log(), /relation "x" does not exist/, 'the psql error is in the supervisor log');
    a.equal(s.current, '0.0.2', '.env (and current) still name the version the database belongs to');
  });

// --- Round 2 minors ---
t.test('auto.json is written atomically (tmp + rename): a link at its path is replaced, never written through',
  { timeout: 20000 }, async (tt) => {
    const fs = require('fs'), os = require('os'), path = require('path');
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'sup-auto-'));
    let sup = null, authz = null;
    tt.after(async () => { await stopChild(sup && sup.child); if (authz) await authz.close(); fs.rmSync(dir, { recursive: true, force: true }); });
    const outside = path.join(dir, 'outside');
    fs.writeFileSync(outside, 'NOT AUTO STATE');
    fs.symlinkSync(outside, path.join(dir, 'auto.json'));
    authz = await fakeAuthz();
    sup = await spawnSupervisor(dir, { APPLY_SUPPORTED: '1', SERVER_BASE: authz.base }, /supervisor on/);
    const r = await fetch(`http://127.0.0.1:${sup.port}/update/auto`, { method: 'POST', headers: ADMIN, body: JSON.stringify({ auto: true }) });
    a.equal(r.status, 200);
    a.ok(fs.lstatSync(path.join(dir, 'auto.json')).isFile(), 'auto.json is a regular file now');
    a.deepEqual(JSON.parse(fs.readFileSync(path.join(dir, 'auto.json'), 'utf8')), { auto: true, skipVersion: null });
    a.equal(fs.readFileSync(outside, 'utf8'), 'NOT AUTO STATE', 'the link target is untouched');
    a.ok(!fs.existsSync(path.join(dir, 'auto.json.tmp')), 'no temp file left behind');
  });

t.test('a successful manual apply of the skipped version clears the skip (auto.json and autoSkipped)',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 40000 }, async (tt) => {
    const fs = require('fs'), path = require('path');
    const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
    fs.writeFileSync(path.join(d.dir, 'auto.json'), JSON.stringify({ auto: false, skipVersion: '0.0.2' }));
    let gh = null, sup = null, authz = null;
    tt.after(async () => {
      await stopChild(sup && sup.child); if (gh) await gh.close(); if (authz) await authz.close();
      fs.rmSync(d.dir, { recursive: true, force: true });
    });
    gh = await fakeGitHub(d.dir, { version: '0.0.2' });
    authz = await fakeAuthz();
    sup = await spawnSupervisor(d.dir, { ...d.env, ...gh.env, APPLY_SUPPORTED: '1', SERVER_BASE: authz.base }, /supervisor on/, ['--require', gh.preload]);
    const status = async () => sup.status();
    const before = await waitFor(async () => { const x = await status(); return x.checkedAt && x; }, 'the startup poll');
    a.equal(before.autoSkipped, '0.0.2');
    const r = await fetch(`http://127.0.0.1:${sup.port}/update/apply`, { method: 'POST', headers: ADMIN });
    a.equal(r.status, 202, 'a manual Update still applies the skipped version');
    const s = await waitFor(async () => { const x = await status(); return x.checkedAt > before.checkedAt && x; }, 'the post-apply poll', 20000);
    a.equal(s.apply.phase, 'done', sup.log());
    a.equal(s.autoSkipped, null, 'the skip is cleared once that version is running');
    a.deepEqual(JSON.parse(fs.readFileSync(path.join(d.dir, 'auto.json'), 'utf8')), { auto: false, skipVersion: null });
    // server.js handed apply.sh the signed manifest's digests, and those are what .env now runs.
    a.match(d.envFile(), /^SERVER_VERSION=0\.0\.2@sha256:a{64}$/m);
    a.match(d.envFile(), /^WEB_VERSION=0\.0\.2@sha256:b{64}$/m);
  });

// --- Images pinned by digest: apply.sh runs exactly the images the signed manifest names. ---
t.test('apply.sh pins server + web by digest (.env <version>@sha256:…), checks compose resolves to them and the pulled '
  + 'images carry them, then pins a release-following supervisor', () => {
  const fs = require('fs');
  const d = makeDeploy('IMAGE_OWNER=mdmesh-app\nSERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nSUPERVISOR_VERSION=latest\nCURRENT_VERSION=0.0.1\n');
  try {
    const r = runScript('apply.sh', applyArgs('0.0.2'), d.env);
    a.equal(r.code, 0, r.all);
    a.match(r.out, /^OK 0\.0\.2$/m);
    a.match(d.envFile(), /^SERVER_VERSION=0\.0\.2@sha256:a{64}$/m);
    a.match(d.envFile(), /^WEB_VERSION=0\.0\.2@sha256:b{64}$/m);
    a.match(d.envFile(), /^CURRENT_VERSION=0\.0\.2$/m, 'CURRENT_VERSION stays a plain version (the supervisor compares it)');
    a.match(d.envFile(), /^SUPERVISOR_VERSION=0\.0\.2@sha256:c{64}$/m, ':latest becomes the release\'s signed supervisor');
    const calls = d.calls();
    const at = (re) => idx(calls, re);
    a.ok(at(/^compose config --images server caddy$/) > -1 && at(/^compose config --images/) < at(/ pg_dump /), calls.join('\n'));
    a.ok(at(new RegExp('^image inspect .* ' + PIN.server.replace(/[.]/g, '\\.') + '$')) > at(/^compose pull /), calls.join('\n'));
    a.ok(at(new RegExp('^image inspect .* ' + PIN.web.replace(/[.]/g, '\\.') + '$')) < at(/^compose up /), calls.join('\n'));
    a.equal(calls.filter((c) => /supervisor/.test(c) && /^compose (pull|up)/.test(c)).length, 0, 'the supervisor is never recreated');
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  // A supervisor version set by hand or by setup.sh (which builds it) is left alone; an earlier pin moves on; unset is pinned.
  for (const [before, after] of [['SUPERVISOR_VERSION=0.0.1\n', /^SUPERVISOR_VERSION=0\.0\.1$/m],
    ['SUPERVISOR_VERSION=0.0.1@sha256:' + 'd'.repeat(64) + '\n', /^SUPERVISOR_VERSION=0\.0\.2@sha256:c{64}$/m],
    ['', /^SUPERVISOR_VERSION=0\.0\.2@sha256:c{64}$/m]]) {
    const d2 = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n' + before);
    try {
      const r = runScript('apply.sh', applyArgs('0.0.2'), d2.env);
      a.equal(r.code, 0, r.all);
      a.match(d2.envFile(), after, before);
    } finally { fs.rmSync(d2.dir, { recursive: true, force: true }); }
  }
});

t.test('apply.sh refuses refs that are missing, malformed or under another owner, before anything changes', () => {
  const fs = require('fs');
  const ENV = 'IMAGE_OWNER=forkco\nSERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nSUPERVISOR_VERSION=latest\nCURRENT_VERSION=0.0.1\n';
  const cases = [
    [applyArgs('0.0.2'), /^ERR the signed release 0\.0\.2 pins its server image at ghcr\.io\/mdmesh-app\/mdmesh-server, but this install pulls ghcr\.io\/forkco\/mdmesh-server \(IMAGE_OWNER=forkco in \.env\).* Nothing was changed\.$/m],
    [['0.0.2'], /^ERR the signed release 0\.0\.2 names no digest for its server image .*Nothing was changed\.$/m],
    [applyArgs('0.0.2', { server: 'ghcr.io/forkco/mdmesh-server@sha256:' + 'a'.repeat(64), web: 'ghcr.io/forkco/mdmesh-web:0.0.2',
      supervisor: 'x' }), /^ERR the signed release 0\.0\.2 has no valid digest for its web image/m],
  ];
  for (const [args, want] of cases) {
    const d = makeDeploy(ENV);
    try {
      const r = runScript('apply.sh', args, d.env);
      a.equal(r.code, 1, r.all);
      a.match(r.err, want);
      a.match(r.out, /^PHASE failed$/m);
      a.doesNotMatch(r.out, /PHASE backup/);
      a.deepEqual(d.calls(), [], 'no docker call at all');
      a.equal(d.envFile(), ENV, '.env untouched');
    } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  }
  // The fork's own pinned images apply.
  const d = makeDeploy(ENV);
  try {
    const own = { server: 'ghcr.io/forkco/mdmesh-server@sha256:' + 'a'.repeat(64), web: 'ghcr.io/forkco/mdmesh-web@sha256:' + 'b'.repeat(64),
      supervisor: 'ghcr.io/forkco/mdmesh-supervisor@sha256:' + 'c'.repeat(64) };
    const r = runScript('apply.sh', applyArgs('0.0.2', own), d.env);
    a.equal(r.code, 0, r.all);
    a.match(d.envFile(), /^SERVER_VERSION=0\.0\.2@sha256:a{64}$/m);
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
});

t.test('apply.sh: a compose file that does not resolve to the pinned refs is refused before the backup; a pulled image '
  + 'without the signed digest changes nothing (no container, no .env)', () => {
  const fs = require('fs');
  // The compose check runs before the backup: a mismatch changes nothing at all.
  for (const [knob, want] of [
    [{ STUB_CONFIG_IMAGES: 'ghcr.io/mdmesh-app/mdmesh-server:0.0.2\nghcr.io/mdmesh-app/mdmesh-web:0.0.2' },
      /^ERR this install's compose file does not resolve to the signed image ghcr\.io\/mdmesh-app\/mdmesh-server:0\.0\.2@sha256:a{64}.*Nothing was changed\.$/m],
    [{ STUB_CONFIG_IMAGES: 'ghcr.io/mdmesh-app/mdmesh-server:0.0.2@sha256:' + 'a'.repeat(64) + '\nghcr.io/mdmesh-app/mdmesh-web:0.0.2' },
      /^ERR this install's compose file does not resolve to the signed image ghcr\.io\/mdmesh-app\/mdmesh-web:0\.0\.2@sha256:b{64}.*Nothing was changed\.$/m],
    [{ STUB_FAIL_RE: '^compose config ' }, /^ERR could not read the compose configuration/m]]) {
    const ENV = 'SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nSUPERVISOR_VERSION=latest\nCURRENT_VERSION=0.0.1\n';
    const d = makeDeploy(ENV);
    try {
      const r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, ...knob });
      a.equal(r.code, 1, r.all);
      a.match(r.err, want);
      a.match(r.out, /^PHASE failed$/m);
      a.doesNotMatch(r.out, /PHASE backup/);
      a.deepEqual(d.calls(), ['compose config --images server caddy'], 'no dump, no pull');
      a.equal(require('fs').readdirSync(d.backups).length, 0, 'no backup, /backups/latest untouched');
      a.equal(d.envFile(), ENV);
    } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  }
  const knobs = [
    [{ STUB_REPO_DIGESTS: 'ghcr.io/mdmesh-app/mdmesh-server@sha256:' + 'e'.repeat(64) },
      /^ERR the pulled image does not carry the signed digest ghcr\.io\/mdmesh-app\/mdmesh-server@sha256:a{64}, so it is not used$/m],
    // The server image is right and the web image isn't.
    [{ STUB_REPO_DIGESTS: PIN.server },
      /^ERR the pulled image does not carry the signed digest ghcr\.io\/mdmesh-app\/mdmesh-web@sha256:b{64}, so it is not used$/m],
    // docker image inspect fails: no image with that digest here.
    [{ STUB_FAIL_RE: '^image inspect ' },
      /^ERR the pulled image does not carry the signed digest ghcr\.io\/mdmesh-app\/mdmesh-server@sha256:a{64}, so it is not used$/m],
    [{ STUB_FAIL_RE: '^image inspect .*mdmesh-web@' },
      /^ERR the pulled image does not carry the signed digest ghcr\.io\/mdmesh-app\/mdmesh-web@sha256:b{64}, so it is not used$/m],
  ];
  for (const [knob, want] of knobs) {
    const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nSUPERVISOR_VERSION=latest\nCURRENT_VERSION=0.0.1\n');
    try {
      const r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, ...knob });
      a.equal(r.code, 1, r.all);
      a.match(r.err, want);
      a.match(r.out, /PHASE rolled_back/);
      const calls = d.calls();
      a.equal(idx(calls, /^compose up /), -1, calls.join('\n'));
      a.equal(idx(calls, /^compose stop /), -1, calls.join('\n'));
      a.match(d.envFile(), /^SERVER_VERSION=0\.0\.1$/m);
      a.match(d.envFile(), /^WEB_VERSION=0\.0\.1$/m);
      a.match(d.envFile(), /^SUPERVISOR_VERSION=latest$/m);
      a.match(d.envFile(), /^CURRENT_VERSION=0\.0\.1$/m);
    } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  }
});

t.test('a release without digests, under another owner or without images for this host: shown as blocked with the reason, '
  + 'not offered or auto-applied; Update refuses it; nothing runs',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 40000 }, async () => {
    const fs = require('fs');
    for (const [opts, envText, want, code] of [
      [{ version: '0.0.2', images: null, apk: Buffer.from('agent 0.0.2') }, '', /names its images by tag only/, 'digests'],
      [{ version: '0.0.2', apk: Buffer.from('agent 0.0.2') }, 'IMAGE_OWNER=forkco\n', /this install pulls ghcr\.io\/forkco\/mdmesh-server \(IMAGE_OWNER=forkco in \.env\)/, 'owner'],
      [{ version: '0.0.2', platforms: 'linux/s390x', apk: Buffer.from('agent 0.0.2') }, '', /has no images for this host \(linux\/[a-z0-9]+\), only for linux\/s390x/, 'platform'],
    ]) {
      const d = makeDeploy(envText + 'SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
      let gh = null, sup = null, authz = null;
      try {
        gh = await fakeGitHub(d.dir, opts);
        authz = await fakeAuthz();
        sup = await spawnSupervisor(d.dir, { ...d.env, ...gh.env, APPLY_SUPPORTED: '1', AUTO_UPDATE: '1', SERVER_BASE: authz.base }, /supervisor on/, ['--require', gh.preload]);
        const status = async () => sup.status();
        const st = await waitFor(async () => { const x = await status(); return x.checkedAt && x; }, 'the startup poll');
        a.equal(st.updateAvailable, false, 'not offered as an update');
        a.equal(st.latest, '0.0.2');
        a.match(st.blocked, want, 'the status says why');
        a.equal(st.blockedCode, code);
        // The running release (0.0.1) has no release here, so enrollment keeps the latest's agent, never a 404.
        a.equal(st.apk && st.apk.of, 'latest');
        a.deepEqual(Buffer.from(await (await fetch(`http://127.0.0.1:${sup.port}/update/agent.apk`)).arrayBuffer()), opts.apk);
        await waitFor(async () => /\[apk\] running release v0\.0\.1 is unknown \(no such release\); offering the latest release's agent/.test(sup.log()), 'the fallback log line');
        // The status is what auto-apply acts on: no apply started (not just no log line yet).
        a.equal(st.apply, null, 'auto-apply leaves it alone');
        await waitFor(async () => /\[update\] not offered: /.test(sup.log()), 'the not-offered log line');
        a.doesNotMatch(sup.log(), /\[auto\]/, 'nor tries it');
        const r = await fetch(`http://127.0.0.1:${sup.port}/update/apply`, { method: 'POST', headers: ADMIN });
        a.equal(r.status, 400);
        a.match((await r.json()).error, want);
        a.deepEqual(d.calls(), [], 'apply.sh never ran');
      } finally {
        await stopChild(sup && sup.child); if (gh) await gh.close(); if (authz) await authz.close();
        fs.rmSync(d.dir, { recursive: true, force: true });
      }
    }
  });

/** A supervisor on this deployment against `gh` (a fakeGitHub), as Docker runs it; `env` adds to or overrides it. */
async function supervisorOn(d, gh, authz, env = {}) {
  const path = require('path');
  return spawnSupervisor(d.dir, { ...d.env, ...gh.env, APPLY_SUPPORTED: '1', SERVER_BASE: authz.base,
    APK_CACHE_DIR: path.join(d.dir, 'apk'), ...env }, /supervisor on/, ['--require', gh.preload]);
}
const envOf = (owner, current = '0.0.1') =>
  `IMAGE_OWNER=${owner}\nSERVER_VERSION=${current}\nWEB_VERSION=${current}\nCURRENT_VERSION=${current}\n`;
const NEW_AGENT = Buffer.from('agent 0.0.2'), RUNNING_AGENT = Buffer.from('agent 0.0.1');
async function statusOf(sup, since = 0) {
  return waitFor(async () => { const x = await sup.status();
    return x.checkedAt && x.checkedAt > since && x; }, 'a poll');
}
async function agentOf(sup) {
  const r = await fetch(`http://127.0.0.1:${sup.port}/update/agent.apk`);
  return r.status === 200 ? Buffer.from(await r.arrayBuffer()) : r.status;
}
/** Runs `body(d, gh, authz)` on a new deployment (.env `envText`) and fake GitHub (`ghOpts`), and cleans up. */
async function withDeploy(envText, ghOpts, body) {
  const fs = require('fs');
  const d = makeDeploy(envText);
  let gh = null, authz = null;
  try {
    gh = await fakeGitHub(d.dir, ghOpts);
    authz = await fakeAuthz();
    await body(d, gh, authz);
  } finally {
    if (gh) await gh.close(); if (authz) await authz.close();
    fs.rmSync(d.dir, { recursive: true, force: true });
  }
}

const OLDER = { version: '0.0.1', apk: RUNNING_AGENT, versionCode: 1 };
const GH = (older = {}) => ({ version: '0.0.2', apk: NEW_AGENT, older: { ...OLDER, ...older } });
const FAST = { POLL_INTERVAL_HOURS: '0.0003' };   // a poll (and a retry) about every second
const logCount = (sup, re) => (sup.log().match(new RegExp(re.source, 'g')) || []).length;

t.test('an agent is never offered ahead of the server: the running release\'s, blocked or not; the latest\'s once the '
  + 'server runs it', { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 30000 }, async () => {
    const fs = require('fs'), path = require('path');
    await withDeploy(envOf('forkco'), GH(), async (d, gh, authz) => {
      // Each phase rewrites .env and restarts the supervisor (as docker compose up -d does), with the same APK cache.
      const phase = async (env, check) => {
        fs.writeFileSync(path.join(d.project, '.env'), env);
        const sup = await supervisorOn(d, gh, authz);
        try { await check(await statusOf(sup), sup); } finally { await stopChild(sup.child); }
      };
      await phase(envOf('forkco'), async (st, sup) => {   // blocked
        a.equal(st.blockedCode, 'owner');
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.1', 'running']);
        a.deepEqual(await agentOf(sup), RUNNING_AGENT);
      });
      await phase(envOf('mdmesh-app'), async (st, sup) => {   // installable, not installed yet
        a.equal(st.updateAvailable, true);
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.1', 'running'], 'update the server first');
        a.deepEqual(await agentOf(sup), RUNNING_AGENT);
      });
      await phase(envOf('mdmesh-app', '0.0.2'), async (st, sup) => {   // the server runs the latest
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.2', 'running']);
        a.deepEqual(await agentOf(sup), NEW_AGENT);
        a.equal(st.apkServed, true, 'this supervisor serves /files/agent.apk');
      });
      await phase(envOf('forkco'), async (st, sup) => {   // back on 0.0.1: the mirrored 0.0.2 isn't offered
        a.equal(st.apk && st.apk.version, '0.0.1');
        a.deepEqual(await agentOf(sup), RUNNING_AGENT);
      });
    });
  });

t.test('the running release\'s agent is kept on disk: a restart with GitHub down offers it; a tampered kept manifest '
  + 'or APK is refused and fetched again', { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 30000 }, async () => {
    const fs = require('fs'), path = require('path');
    await withDeploy(envOf('mdmesh-app'), GH({ unlisted: true }), async (d, gh, authz) => {
      const run = async (check) => { const sup = await supervisorOn(d, gh, authz); try { await check(sup); } finally { await stopChild(sup.child); } };
      await run(async (sup) => {
        const st = await statusOf(sup);
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.1', 'running']);
        await waitFor(async () => (await statusOf(sup)).apk.available, 'agent 0.0.1 mirrored');
      });
      a.ok(fs.existsSync(path.join(d.dir, 'apk', 'v0.0.1.manifest.json')), 'its manifest is kept');
      gh.control.down = true;
      await run(async (sup) => {
        const st = await statusOf(sup);
        a.match(st.error, /github 500/);
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.1', 'running'], 'from disk, with GitHub down');
        a.deepEqual(await agentOf(sup), RUNNING_AGENT);
      });
      // A kept manifest that no longer verifies: removed, nothing offered while GitHub is down, fetched again after.
      fs.writeFileSync(path.join(d.dir, 'apk', 'v0.0.1.manifest.json'), '{"version":"0.0.1","components":{"apk":{"versionCode":1,"sha256":"' + 'b'.repeat(64) + '"}}}');
      await run(async (sup) => {
        const st = await statusOf(sup);
        a.equal(st.apk, null);
        a.match(sup.log(), /the kept manifest of 0\.0\.1 is not usable \(minisign signature check failed/);
        a.ok(!fs.existsSync(path.join(d.dir, 'apk', 'v0.0.1.manifest.json')));
      });
      gh.control.down = false;
      const tags = gh.hits.tags;
      fs.writeFileSync(path.join(d.dir, 'apk', 'agent-1.apk'), 'tampered');
      await run(async (sup) => {
        const st = await statusOf(sup);
        a.equal(st.apk && st.apk.version, '0.0.1');
        a.equal(gh.hits.tags, tags + 1, 'looked up again');
        a.deepEqual(await agentOf(sup), RUNNING_AGENT, 'the tampered APK is downloaded again, not served');
      });
    });
  });

t.test('a failed lookup of the running release (403, 5xx) offers nothing, never the latest, and is retried; a 404 means '
  + 'no such release, and the latest\'s agent is offered', { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 30000 }, async () => {
    await withDeploy(envOf('mdmesh-app'), GH({ unlisted: true }), async (d, gh, authz) => {
      gh.control.tagStatus = 403;   // a rate limit: GitHub never says 403 for a missing release
      const sup = await supervisorOn(d, gh, authz, FAST);
      try {
        const st = await statusOf(sup);
        a.equal(st.apk, null, 'not the latest release\'s agent');
        a.equal(await agentOf(sup), 404);
        await waitFor(async () => /could not be looked up yet; offering none, retrying/.test(sup.log()), 'the log line');
        gh.control.tagStatus = null;
        const ok = await waitFor(async () => { const x = await statusOf(sup); return x.apk && x; }, 'the retry');
        a.deepEqual([ok.apk.version, ok.apk.of], ['0.0.1', 'running']);
      } finally { await stopChild(sup.child); }
    });
    await withDeploy(envOf('mdmesh-app'), { version: '0.0.2', apk: NEW_AGENT }, async (d, gh, authz) => {
      const sup = await supervisorOn(d, gh, authz);   // no v0.0.1 release: the tag lookup answers 404
      try {
        const st = await statusOf(sup);
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.2', 'latest']);
        a.deepEqual(await agentOf(sup), NEW_AGENT);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('a running release whose manifest doesn\'t verify (another key) offers nothing, saying why',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async () => {
    await withDeploy(envOf('mdmesh-app'), GH({ otherKey: true }), async (d, gh, authz) => {
      const sup = await supervisorOn(d, gh, authz);
      try {
        const st = await statusOf(sup);
        a.equal(st.apk, null);
        a.equal(await agentOf(sup), 404);
        await waitFor(async () => /running release v0\.0\.1 has no verified agent \(manifest not verified: minisign signature check failed/.test(sup.log()), 'the log line');
      } finally { await stopChild(sup.child); }
    });
  });

t.test('an unknown running version (a -dev build) offers the latest release\'s agent, logged once',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async () => {
    await withDeploy(envOf('forkco', '0.0.1-dev'), GH(), async (d, gh, authz) => {
      const sup = await supervisorOn(d, gh, authz, FAST);
      try {
        const st = await statusOf(sup);
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.2', 'latest']);
        a.deepEqual(await agentOf(sup), NEW_AGENT);
        await statusOf(sup, st.checkedAt);
        a.equal(logCount(sup, /\[apk\] running release v0\.0\.1-dev is unknown \(not a published release version\)/), 1);
        a.equal(gh.hits.tags, 0, 'not looked up');
      } finally { await stopChild(sup.child); }
    });
  });

t.test('the running release\'s agent is resolved once per version (from the list, no tag lookup)',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async () => {
    await withDeploy(envOf('mdmesh-app'), GH(), async (d, gh, authz) => {
      const sup = await supervisorOn(d, gh, authz, FAST);
      try {
        let st = await statusOf(sup);
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.1', 'running']);
        st = await statusOf(sup, st.checkedAt);
        st = await statusOf(sup, st.checkedAt);
        a.equal(gh.hits.tags, 0, 'found in the release list');
        a.equal(gh.hits.got.filter((x) => x === 'v0.0.1/manifest.json').length, 1, 'its manifest fetched once');
      } finally { await stopChild(sup.child); }
    });
  });

t.test('the offer follows the running version at once (apply, rollback); ?v= serves an older verified agent, refuses '
  + 'one newer than the server (409), and an unknown one (404)', { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 40000 }, async () => {
    const fs = require('fs'), path = require('path');
    // failAfter: polls after the first one fail, so only the offer on a version change can switch the agent.
    await withDeploy(envOf('mdmesh-app'), { ...GH(), failAfter: 1 }, async (d, gh, authz) => {
      fs.writeFileSync(path.join(d.dir, 'recovery.token'), 'tok123');
      const sup = await supervisorOn(d, gh, authz, { PATH: slowRollbackCheck(d.dir, d.env.PATH) });
      const status = async () => sup.status();
      const get = (q) => fetch(`http://127.0.0.1:${sup.port}/update/agent.apk${q}`);
      try {
        const st = await statusOf(sup);
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.1', 'running']);

        await waitFor(async () => (await status()).apk.available, 'agent 0.0.1 mirrored');
        // GitHub is gone from here on (agent downloads aside): only the manifest the first poll verified can make
        // 0.0.2's offer, in the very status that says the apply is done.
        gh.control.down = true;
        a.equal((await fetch(`http://127.0.0.1:${sup.port}/update/apply`, { method: 'POST', headers: ADMIN })).status, 202);
        const applied = await waitFor(async () => { const x = await status(); return x.apply && x.apply.phase === 'done' && x; }, 'the apply', 20000);
        a.equal(applied.current, '0.0.2');
        a.deepEqual(applied.rollback && [applied.rollback.to, applied.rollback.from], ['0.0.1', '0.0.2'], 'its backup, at once');
        a.deepEqual(applied.apk && [applied.apk.version, applied.apk.of], ['0.0.2', 'running'], 'at once, with GitHub down');
        gh.control.down = false;
        a.deepEqual(await agentOf(sup), NEW_AGENT);
        a.deepEqual(Buffer.from(await (await get('?v=1')).arrayBuffer()), RUNNING_AGENT, 'an older rollout gets its own bytes');
        a.equal((await get('?v=7')).status, 404, 'an agent never seen');

        const rb = await fetch(`http://127.0.0.1:${sup.port}/update/rollback`, { method: 'POST',
          headers: { 'X-MDMesh-Console': '1', 'X-Recovery-Token': 'tok123' } });
        a.equal(rb.status, 202, await rb.text());
        const back = await waitFor(async () => { const x = await status(); return x.apply && x.apply.phase === 'rolled_back' && x; }, 'the rollback', 20000);
        a.equal(back.current, '0.0.1');
        a.equal(back.rollback, null, 'the backup is used, at once');
        a.deepEqual(back.apk && [back.apk.version, back.apk.of], ['0.0.1', 'running'], 'at once');
        a.deepEqual(await agentOf(sup), RUNNING_AGENT);
        const newer = await get('?v=999');
        a.equal(newer.status, 409, 'a rollout of 0.0.2 stops at the rolled-back server');
        a.match((await newer.json()).error, /agent 0\.0\.2 is newer than this server \(0\.0\.1\)/);
        // A cached file changed after it was checked is checked again before it's served, and downloaded again.
        fs.writeFileSync(path.join(d.dir, 'apk', 'agent-1.apk'), 'tampered while running');
        a.deepEqual(await agentOf(sup), RUNNING_AGENT);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('a slow lookup for the version that was running can\'t replace the offer for the new one',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 40000 }, async () => {
    // 0.0.1 is only found by tag, slowly; the server is updated to 0.0.2 while that lookup is still on its way.
    await withDeploy(envOf('mdmesh-app'), { ...GH({ unlisted: true }), failAfter: 1 }, async (d, gh, authz) => {
      gh.control.tagDelayMs = 3000;
      const sup = await supervisorOn(d, gh, authz);
      const status = async () => sup.status();
      try {
        // The first poll has verified 0.0.2 and is now waiting on 0.0.1's lookup: update while it does.
        await waitFor(async () => gh.hits.tags >= 1, 'the old lookup started');
        a.equal((await fetch(`http://127.0.0.1:${sup.port}/update/apply`, { method: 'POST', headers: ADMIN })).status, 202);
        await waitFor(async () => { const x = await status(); return x.apply && x.apply.phase === 'done' && x.apk && x.apk.version === '0.0.2'; }, 'the new offer', 20000);
        await new Promise((res) => setTimeout(res, 3500));   // the old lookup has answered by now
        const after = await status();
        a.deepEqual(after.apk && [after.apk.version, after.apk.of], ['0.0.2', 'running'], 'not replaced by 0.0.1\'s');
        a.deepEqual(await agentOf(sup), NEW_AGENT);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('nothing in the offer path can stop the supervisor: with no temp directory it logs, offers nothing and keeps '
  + 'serving', { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async () => {
    const path = require('path');
    await withDeploy(envOf('mdmesh-app'), GH({ unlisted: true }), async (d, gh, authz) => {
      const sup = await supervisorOn(d, gh, authz, { ...FAST, TMPDIR: path.join(d.dir, 'no-such-dir') });
      try {
        let st = await statusOf(sup);
        st = await statusOf(sup, st.checkedAt);   // a second poll: still up
        a.equal(st.apk, null);
        a.match(st.error, /manifest not verified: download or check failed/);
        a.equal((await fetch(`http://127.0.0.1:${sup.port}/healthz`)).status, 200);
        a.equal(sup.child.exitCode, null, 'still running');
      } finally { await stopChild(sup.child); }
    });
  });

t.test('a running release that was not published yet (404) is asked again each poll: once published, its agent is '
  + 'offered, not the newer latest', { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async () => {
    await withDeploy(envOf('mdmesh-app'), GH(), async (d, gh, authz) => {
      gh.control.hide.add('v0.0.1');
      const sup = await supervisorOn(d, gh, authz, FAST);
      try {
        let st = await statusOf(sup);
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.2', 'latest'], 'unknown while unpublished');
        gh.control.hide.clear();
        st = await waitFor(async () => { const x = await statusOf(sup, st.checkedAt); return x.apk && x.apk.version === '0.0.1' && x; }, 'the published release');
        a.equal(st.apk.of, 'running');
        a.deepEqual(await agentOf(sup), RUNNING_AGENT);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('?v= finds an agent kept on disk after a restart (a rollout started before an update); still 409 when newer than '
  + 'the server', { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 30000 }, async () => {
    const fs = require('fs'), path = require('path');
    await withDeploy(envOf('mdmesh-app'), GH(), async (d, gh, authz) => {
      const run = async (current, check) => {
        fs.writeFileSync(path.join(d.project, '.env'), envOf('mdmesh-app', current));
        const sup = await supervisorOn(d, gh, authz);
        try { await check(sup); } finally { await stopChild(sup.child); }
      };
      const mirrored = async (sup) => { await waitFor(async () => (await statusOf(sup)).apk.available, 'the agent mirrored'); };
      await run('0.0.1', mirrored);   // 0.0.1 runs: its agent is resolved, kept and mirrored
      await run('0.0.2', mirrored);   // updated to 0.0.2: the same for 0.0.2
      gh.control.down = true;         // restarts with GitHub down from here on
      await run('0.0.2', async (sup) => {
        await statusOf(sup);
        const r = await fetch(`http://127.0.0.1:${sup.port}/update/agent.apk?v=1`);
        a.equal(r.status, 200);
        a.deepEqual(Buffer.from(await r.arrayBuffer()), RUNNING_AGENT, 'offline, from the kept manifest and cache');
      });
      await run('0.0.1', async (sup) => {   // rolled back: the kept 0.0.2 is newer than the server
        await statusOf(sup);
        a.equal((await fetch(`http://127.0.0.1:${sup.port}/update/agent.apk?v=999`)).status, 409);
      });
    });
  });

t.test('a kept manifest is checked: another version\'s under this name is removed; minisign failing to run removes '
  + 'nothing', { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 30000 }, async () => {
    const fs = require('fs'), path = require('path');
    await withDeploy(envOf('mdmesh-app', '0.0.2'), GH(), async (d, gh, authz) => {
      const run = async (env, check) => { const sup = await supervisorOn(d, gh, authz, env); try { await check(sup); } finally { await stopChild(sup.child); } };
      await run({}, async (sup) => { await waitFor(async () => (await statusOf(sup)).apk, 'the offer'); });
      const kept = (v, ext) => path.join(d.dir, 'apk', `v${v}.${ext}`);
      a.ok(fs.existsSync(kept('0.0.2', 'manifest.json')));
      // minisign can't start (not on PATH): the kept manifest can't be checked, so nothing is offered, and it stays.
      gh.control.down = true;
      await run({ PATH: path.join(d.dir, 'empty-path') }, async (sup) => {
        const st = await statusOf(sup);
        a.equal(st.apk, null);
        await waitFor(async () => /the kept manifest of 0\.0\.2 can't be checked now/.test(sup.log()), 'the log line');
      });
      a.ok(fs.existsSync(kept('0.0.2', 'manifest.json')), 'not removed');
      await run({}, async (sup) => { a.equal((await statusOf(sup)).apk.version, '0.0.2', 'checked and used once minisign runs'); });
      // 0.0.2's signed manifest kept under 0.0.1's name: signed, but for another version — refused and removed.
      for (const ext of ['manifest.json', 'manifest.json.minisig', 'asset.json']) fs.copyFileSync(kept('0.0.2', ext), kept('0.0.1', ext));
      fs.writeFileSync(path.join(d.project, '.env'), envOf('mdmesh-app', '0.0.1'));
      await run({}, async (sup) => {
        const st = await statusOf(sup);
        a.equal(st.apk, null, 'not 0.0.2\'s agent, and GitHub is down');
        a.match(sup.log(), /the kept manifest of 0\.0\.1 is not usable \(manifest of another version\)/);
      });
      a.ok(!fs.existsSync(kept('0.0.1', 'manifest.json')));
    });
  });

t.test('after a rollback to a version not yet known, the old (newer) agent is dropped at once, and the running release '
  + 'is looked up once though two lookups start', { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 40000 }, async () => {
    const fs = require('fs'), path = require('path');
    await withDeploy(envOf('mdmesh-app', '0.0.2'), GH({ unlisted: true }), async (d, gh, authz) => {
      armBackup(d, V1, '0.0.2');
      fs.writeFileSync(path.join(d.dir, 'recovery.token'), 'tok123');
      const sup = await supervisorOn(d, gh, authz);
      const status = async () => sup.status();
      try {
        a.deepEqual((await statusOf(sup)).apk.version, '0.0.2');
        a.equal(gh.hits.tags, 0);
        gh.control.tagDelayMs = 2000;
        const rb = await fetch(`http://127.0.0.1:${sup.port}/update/rollback`, { method: 'POST',
          headers: { 'X-MDMesh-Console': '1', 'X-Recovery-Token': 'tok123' } });
        a.equal(rb.status, 202, await rb.text());
        const back = await waitFor(async () => { const x = await status(); return x.apply && x.apply.phase === 'rolled_back' && x; }, 'the rollback', 20000);
        a.equal(back.current, '0.0.1');
        a.equal(back.apk, null, 'not 0.0.2\'s agent while 0.0.1\'s is looked up');
        a.equal((await fetch(`http://127.0.0.1:${sup.port}/update/agent.apk`)).status, 404);
        const ok = await waitFor(async () => { const x = await status(); return x.apk && x; }, 'the running agent', 20000);
        a.deepEqual([ok.apk.version, ok.apk.of], ['0.0.1', 'running']);
        a.equal(gh.hits.tags, 1, 'the re-offer and the follow-up poll shared one lookup');
      } finally { await stopChild(sup.child); }
    });
  });

t.test('native: a published agent newer than the server is removed when nothing replaces it',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async () => {
    const fs = require('fs'), path = require('path');
    await withDeploy('', GH({ unlisted: true }), async (d, gh, authz) => {
      const pub = path.join(d.dir, 'files', 'agent.apk');
      fs.mkdirSync(path.dirname(pub), { recursive: true });
      fs.writeFileSync(pub, NEW_AGENT);   // the installer published 0.0.2's agent; the server runs 0.0.1
      gh.control.tagStatus = 403;         // 0.0.1's agent can't be looked up yet
      const sup = await supervisorOn(d, gh, authz, { APPLY_SUPPORTED: '0', CURRENT_VERSION: '0.0.1', PUBLISH_APK_TO: pub });
      try {
        const st = await statusOf(sup);
        a.equal(st.apk, null);
        a.equal(st.apkServed, false);
        a.ok(!fs.existsSync(pub), 'removed');
        a.match(sup.log(), /removed the published agent 0\.0\.2: it is newer than this server \(0\.0\.1\)/);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('a server on the latest release takes its agent from the manifest the poll verified: no second download',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async () => {
    await withDeploy(envOf('mdmesh-app', '0.0.2'), GH(), async (d, gh, authz) => {
      const sup = await supervisorOn(d, gh, authz);
      try {
        const st = await statusOf(sup);
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.2', 'running']);
        a.equal(gh.hits.got.filter((x) => x === 'v0.0.2/manifest.json').length, 1);
        a.equal(gh.hits.tags, 0);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('a running release whose manifest didn\'t verify is asked again each poll: once it does, its agent is offered',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async () => {
    await withDeploy(envOf('mdmesh-app'), GH({ otherKey: true }), async (d, gh, authz) => {
      const sup = await supervisorOn(d, gh, authz, FAST);
      try {
        let st = await statusOf(sup);
        a.equal(st.apk, null, 'signed by another key: nothing');
        gh.control.otherKey.clear();   // re-signed with the release key
        st = await waitFor(async () => { const x = await statusOf(sup, st.checkedAt); return x.apk && x; }, 'the re-signed release');
        a.deepEqual([st.apk.version, st.apk.of], ['0.0.1', 'running']);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('?v= serves any verified agent while the running version is unknown (0.0.0): no 409',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 30000 }, async () => {
    const fs = require('fs'), path = require('path');
    await withDeploy(envOf('mdmesh-app'), GH(), async (d, gh, authz) => {
      let sup = await supervisorOn(d, gh, authz);   // 0.0.1 runs: its agent is kept and mirrored
      try { await waitFor(async () => (await statusOf(sup)).apk.available, 'agent 0.0.1 mirrored'); } finally { await stopChild(sup.child); }
      fs.writeFileSync(path.join(d.project, '.env'), envOf('mdmesh-app', '0.0.0'));
      sup = await supervisorOn(d, gh, authz);
      try {
        const st = await statusOf(sup);
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.2', 'latest']);
        const r = await fetch(`http://127.0.0.1:${sup.port}/update/agent.apk?v=1`);   // 0.0.1: newer than 0.0.0, not offered
        a.equal(r.status, 200);
        a.deepEqual(Buffer.from(await r.arrayBuffer()), RUNNING_AGENT);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('native, restarted while GitHub is down: a published agent newer than the server is removed (known from the '
  + 'kept store); one that isn\'t newer, or isn\'t a known agent (hosted by hand), stays',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 40000 }, async () => {
    const fs = require('fs'), path = require('path');
    await withDeploy('', GH(), async (d, gh, authz) => {
      const pub = path.join(d.dir, 'files', 'agent.apk');
      fs.mkdirSync(path.dirname(pub), { recursive: true });
      const run = async (current, check) => {
        const sup = await supervisorOn(d, gh, authz, { APPLY_SUPPORTED: '0', CURRENT_VERSION: current, PUBLISH_APK_TO: pub });
        try { await check(sup); } finally { await stopChild(sup.child); }
      };
      // 0.0.1, then 0.0.2 ran here: both releases' manifests are kept.
      for (const v of ['0.0.1', '0.0.2']) await run(v, async (sup) => { await waitFor(async () => (await statusOf(sup)).apk.available, v); });
      gh.control.down = true;
      const published = async (current, bytes, expect) => {
        fs.writeFileSync(pub, bytes);
        await run(current, async (sup) => { const st = await statusOf(sup); a.equal(st.apk, null, current); });
        a.equal(fs.existsSync(pub), expect, `${current}: ${expect ? 'kept' : 'removed'}`);
      };
      await published('0.0.3', NEW_AGENT, true);                       // 0.0.2's agent on a 0.0.3 server: not newer
      await published('0.0.4', Buffer.from('hosted by hand'), true);   // not a known agent
      // A downgrade to a version never run here (nothing kept for it, GitHub down): 0.0.2's agent is newer, so it goes.
      await published('0.0.0-rc.1', NEW_AGENT, false);
    });
  });

t.test('an unreadable cached APK (a directory at its path) is not cached: the supervisor keeps running',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async () => {
    const fs = require('fs'), path = require('path');
    await withDeploy(envOf('mdmesh-app'), GH(), async (d, gh, authz) => {
      let sup = await supervisorOn(d, gh, authz);
      try { await waitFor(async () => (await statusOf(sup)).apk.available, 'mirrored'); } finally { await stopChild(sup.child); }
      const p = path.join(d.dir, 'apk', 'agent-1.apk');
      fs.rmSync(p); fs.mkdirSync(p);   // at start-up the kept agent is offered, and its cached copy checked
      gh.control.down = true;
      sup = await supervisorOn(d, gh, authz);
      try {
        const st = await statusOf(sup);
        a.deepEqual(st.apk && [st.apk.version, st.apk.available], ['0.0.1', false]);
        a.equal(sup.child.exitCode, null, 'still running');
        a.equal((await fetch(`http://127.0.0.1:${sup.port}/healthz`)).status, 200);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('a kept manifest whose kept asset entry doesn\'t fit it is removed and fetched again, not taken as "unknown"',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async () => {
    const fs = require('fs'), path = require('path');
    await withDeploy(envOf('mdmesh-app'), GH(), async (d, gh, authz) => {
      let sup = await supervisorOn(d, gh, authz);
      try { await statusOf(sup); } finally { await stopChild(sup.child); }
      const asset = path.join(d.dir, 'apk', 'v0.0.1.asset.json');
      fs.writeFileSync(asset, JSON.stringify({ name: 'something-else.apk', url: 'https://x', browser_download_url: 'https://x' }));
      sup = await supervisorOn(d, gh, authz);
      try {
        const st = await statusOf(sup);
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.1', 'running'], 'not the latest\'s agent');
        a.match(sup.log(), /the kept manifest of 0\.0\.1 is not usable \(its kept asset entry doesn't fit it/);
        a.equal(JSON.parse(fs.readFileSync(asset, 'utf8')).name, 'mdmesh-agent.apk', 'kept again from GitHub');
      } finally { await stopChild(sup.child); }
    });
  });

t.test('a failed lookup is retried within the retry interval, not only at the next poll',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 30000 }, async () => {
    await withDeploy(envOf('mdmesh-app'), GH({ unlisted: true }), async (d, gh, authz) => {
      gh.control.tagStatus = 403;
      // A poll every 36 s, so a retry every 3.6 s: the agent must come from a retry, with no second poll.
      const sup = await supervisorOn(d, gh, authz, { POLL_INTERVAL_HOURS: '0.01' });
      try {
        const st = await statusOf(sup);
        a.equal(st.apk, null);
        gh.control.tagStatus = null;
        const ok = await waitFor(async () => { const x = await sup.status(); return x.apk && x; }, 'the retry', 15000);
        a.deepEqual([ok.apk.version, ok.apk.of], ['0.0.1', 'running']);
        a.equal(gh.hits.releases, 1, 'no second poll');
      } finally { await stopChild(sup.child); }
    });
  });

t.test('the kept agent of the running release is offered at start-up, before the first poll answers',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async () => {
    await withDeploy(envOf('mdmesh-app'), GH(), async (d, gh, authz) => {
      let sup = await supervisorOn(d, gh, authz);
      try { await waitFor(async () => (await statusOf(sup)).apk.available, 'mirrored'); } finally { await stopChild(sup.child); }
      gh.control.listDelayMs = 3000;
      sup = await supervisorOn(d, gh, authz);
      try {
        const st = await sup.status();
        a.equal(st.checkedAt, null, 'the first poll hasn\'t answered');
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.1', 'running']);
        a.deepEqual(await agentOf(sup), RUNNING_AGENT);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('?v= serves a kept agent newer than a running release that GitHub doesn\'t know (404): no 409',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 30000 }, async () => {
    const fs = require('fs'), path = require('path');
    await withDeploy(envOf('mdmesh-app'), GH(), async (d, gh, authz) => {
      let sup = await supervisorOn(d, gh, authz);   // 0.0.1 ran here: its agent is kept
      try { await waitFor(async () => (await statusOf(sup)).apk.available, 'mirrored'); } finally { await stopChild(sup.child); }
      fs.writeFileSync(path.join(d.project, '.env'), envOf('mdmesh-app', '0.0.0-rc.1'));   // a release-shaped version, 404 by tag
      sup = await supervisorOn(d, gh, authz);
      try {
        const st = await statusOf(sup);
        a.deepEqual(st.apk && [st.apk.version, st.apk.of], ['0.0.2', 'latest']);
        a.match(sup.log(), /running release v0\.0\.0-rc\.1 is unknown \(no such release\)/);
        const r2 = await fetch(`http://127.0.0.1:${sup.port}/update/agent.apk?v=1`);
        a.equal(r2.status, 200);
        a.deepEqual(Buffer.from(await r2.arrayBuffer()), RUNNING_AGENT);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('an agent whose download outlasts a rollback that makes it newer than the server is refused (409), not served',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 40000 }, async () => {
    const fs = require('fs'), path = require('path');
    await withDeploy(envOf('mdmesh-app', '0.0.2'), GH(), async (d, gh, authz) => {
      armBackup(d, V1, '0.0.2');
      fs.writeFileSync(path.join(d.dir, 'recovery.token'), 'tok123');
      gh.control.apkDelayMs = 4000;   // 0.0.2's agent takes a while to mirror
      const sup = await supervisorOn(d, gh, authz);
      const status = async () => sup.status();
      try {
        a.equal((await statusOf(sup)).apk.version, '0.0.2');
        const download = fetch(`http://127.0.0.1:${sup.port}/update/agent.apk`);   // waits for the mirror
        const rb = await fetch(`http://127.0.0.1:${sup.port}/update/rollback`, { method: 'POST',
          headers: { 'X-MDMesh-Console': '1', 'X-Recovery-Token': 'tok123' } });
        a.equal(rb.status, 202, await rb.text());
        await waitFor(async () => { const x = await status(); return x.apply && x.apply.phase === 'rolled_back'; }, 'the rollback', 20000);
        const r = await download;
        a.equal(r.status, 409, 'the 0.0.2 agent is not sent to a 0.0.1 server');
        a.match((await r.json()).error, /agent 0\.0\.2 is newer than this server \(0\.0\.1\)/);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('native: a publish that failed (no files directory yet) is tried again at the next offer',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async () => {
    const fs = require('fs'), path = require('path');
    await withDeploy('', GH(), async (d, gh, authz) => {
      const files = path.join(d.dir, 'files'), pub = path.join(files, 'agent.apk');
      fs.writeFileSync(files, 'a file where the directory should be');   // the copy can't be made
      const sup = await supervisorOn(d, gh, authz, { ...FAST, APPLY_SUPPORTED: '0', CURRENT_VERSION: '0.0.1', PUBLISH_APK_TO: pub });
      try {
        await waitFor(async () => /\[apk\] publish failed/.test(sup.log()), 'the failed publish');
        fs.rmSync(files); fs.mkdirSync(files);
        await waitFor(async () => fs.existsSync(pub), 'published at a later offer');
        a.deepEqual(fs.readFileSync(pub), RUNNING_AGENT);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('with no agent anywhere (the latest release has none, the running release has none), none is offered: '
  + 'apk is null, which the console\'s Enroll page warns about', { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 20000 }, async () => {
    await withDeploy(envOf('forkco'), { version: '0.0.2' }, async (d, gh, authz) => {
      const sup = await supervisorOn(d, gh, authz);
      try {
        const st = await statusOf(sup);
        a.equal(st.blockedCode, 'owner');
        a.equal(st.apk, null);
        a.equal(await agentOf(sup), 404);
      } finally { await stopChild(sup.child); }
    });
  });

t.test('restore_db: the lock bound is a fixed 60s; no environment value reaches the SQL (not even with a newline)', () => {
  const fs = require('fs');
  // The knob was never wired through compose, and a line-based check let "5s\n<anything>" through: it is gone.
  for (const val of ['5s', "5s\n'; DROP TABLE x; --", '0']) {
    const d = rollbackDeploy();
    try {
      const r = runScript('rollback.sh', [], { ...d.env, RESTORE_LOCK_TIMEOUT: val });
      a.equal(r.code, 0, r.all);
      const call = d.calls().find((c) => PSQL_RE.test(c));
      a.ok(call.includes("-c BEGIN -c SET lock_timeout = '60s' -c"), JSON.stringify(val) + ': ' + call);
      a.ok(fs.readFileSync(d.log + '.stdin', 'utf8').includes("SET lock_timeout = '60s';"));
      a.ok(!call.includes('DROP TABLE'));
    } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  }
});

t.test('backups are private (umask 077): the dump (password hashes), the .env snapshot, the pointer and restore.log are 0600; '
  + 'the host .env keeps its mode', () => {
  const fs = require('fs'), path = require('path');
  const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
  try {
    fs.chmodSync(path.join(d.project, '.env'), 0o644);
    // umask 022 in the caller (like the supervisor process): the scripts must tighten it themselves.
    const r = cp.spawnSync('bash', ['-c', 'umask 022; exec bash "$0" "$@"', path.join(__dirname, 'apply.sh'), ...applyArgs('0.0.2')],
      { env: { ...d.env, STUB_CURL_FAIL: '1', HEALTH_TIMEOUT: '0', STUB_PSQL_FAIL: '1' }, encoding: 'utf8' });
    // health fails → rollback with a restore, which fails → restore.log written too, and the pointer kept for Roll back
    a.equal(r.status, 1, r.stdout + r.stderr);
    const stamp = fs.readFileSync(path.join(d.backups, 'latest'), 'utf8').trim();
    for (const f of [stamp + '.sql', stamp + '.env', 'latest', stamp + '.restore.log']) {
      a.equal(fs.statSync(path.join(d.backups, f)).mode & 0o777, 0o600, f);
    }
    a.equal(fs.statSync(path.join(d.project, '.env')).mode & 0o777, 0o644, 'the host .env (sed -i / >>) keeps its mode');
  } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
});

// --- Round 3 (polish review) ---
// The lock_timeout rewrite must touch only the pg_dump preamble's `SET lock_timeout = 0;` — never a COPY data row or
// a function-body line that happens to read the same (the first version rewrote every whole-line match).
t.test('restore_db rewrites only the preamble SET lock_timeout = 0; data rows and function bodies reach psql byte-exact', () => {
  const fs = require('fs'), path = require('path');
  const pre = '--\n-- PostgreSQL database dump\n--\n\n\\restrict abc123\n\n-- Dumped from database version 14.24\n\n'
    + 'SET statement_timeout = 0;\n';
  const body = "SET idle_in_transaction_session_timeout = 0;\nSELECT pg_catalog.set_config('search_path', '', false);\n"
    + 'SET client_min_messages = warning;\n\nCREATE TABLE public.t (x text);\n'
    + 'CREATE FUNCTION public.f() RETURNS integer LANGUAGE plpgsql AS $$\nBEGIN\nSET lock_timeout = 0;\nRETURN 1;\nEND $$;\n'
    + 'COPY public.t (x) FROM stdin;\nSET lock_timeout = 0;\nkeep me\n\\.\n\nSET lock_timeout = 0;\n'
    + '\n--\n-- PostgreSQL database dump complete\n--\n\n\\unrestrict abc123\n\n';
  const cases = [
    // [dump, expected psql stdin: the dump, then the COMMIT]
    [pre + 'SET lock_timeout = 0;\n' + body, pre + "SET lock_timeout = '60s';\n" + body + 'COMMIT;\n'],
    // No preamble line at all: nothing may be rewritten (the first whole-line match is then a data row).
    [pre + body, pre + body + 'COMMIT;\n'],
  ];
  for (const [dump, want] of cases) {
    const d = rollbackDeploy();
    try {
      fs.writeFileSync(path.join(d.backups, '20260927-120000.sql'), dump);
      const r = runScript('rollback.sh', [], d.env);
      a.equal(r.code, 0, r.all);
      a.equal(fs.readFileSync(d.log + '.stdin', 'utf8'), want);
    } finally { fs.rmSync(d.dir, { recursive: true, force: true }); }
  }
});

t.test('the skip is cleared at start-up when that version is already running (nothing left to protect)', { timeout: 20000 }, async (tt) => {
  const fs = require('fs'), path = require('path');
  const d = makeDeploy('SERVER_VERSION=0.0.2\nWEB_VERSION=0.0.2\nCURRENT_VERSION=0.0.2\n'); // reached 0.0.2 outside the supervisor
  fs.writeFileSync(path.join(d.dir, 'auto.json'), JSON.stringify({ auto: true, skipVersion: '0.0.2' }));
  let sup = null;
  tt.after(async () => { await stopChild(sup && sup.child); fs.rmSync(d.dir, { recursive: true, force: true }); });
  sup = await spawnSupervisor(d.dir, { ...d.env, APPLY_SUPPORTED: '1', SERVER_BASE: 'http://127.0.0.1:9' }, /supervisor on/);
  const s = await waitFor(async () => { const x = await sup.status(); return x.checkedAt && x; }, 'status');
  a.equal(s.autoSkipped, null);
  a.deepEqual(JSON.parse(fs.readFileSync(path.join(d.dir, 'auto.json'), 'utf8')), { auto: true, skipVersion: null });
});

t.test('after a failed apply whose restore also failed, the skip is KEPT while that failure is live; the refusal advises '
  + 'Roll back only if unhealthy; a restart keeps it (the failed run is restored from last-run.json)', { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 40000 }, async (tt) => {
  const fs = require('fs'), path = require('path');
  const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
  let gh = null, sup = null, authz = null;
  tt.after(async () => {
    await stopChild(sup && sup.child); if (gh) await gh.close(); if (authz) await authz.close();
    fs.rmSync(d.dir, { recursive: true, force: true });
  });
  gh = await fakeGitHub(d.dir, { version: '0.0.2' });
  authz = await fakeAuthz();
  // Health fails → rollback → the restore fails: .env (and current) stay on 0.0.2, the server is left stopped.
  const env = { ...d.env, ...gh.env, APPLY_SUPPORTED: '1', SERVER_BASE: authz.base, STUB_CURL_FAIL: '1', HEALTH_TIMEOUT: '0', STUB_PSQL_FAIL: '1' };
  sup = await spawnSupervisor(d.dir, env, /supervisor on/, ['--require', gh.preload]);
  const status = async () => sup.status();
  const before = await waitFor(async () => { const x = await status(); return x.checkedAt && x; }, 'the startup poll');
  a.equal((await fetch(`http://127.0.0.1:${sup.port}/update/apply`, { method: 'POST', headers: ADMIN })).status, 202);
  const s = await waitFor(async () => { const x = await status(); return x.checkedAt > before.checkedAt && x; }, 'the post-apply poll', 20000);
  a.equal(s.apply.phase, 'failed', sup.log());
  a.equal(s.current, '0.0.2');
  a.equal(s.autoSkipped, '0.0.2', 'kept: a by-hand rollback plus a restart must not let auto re-apply 0.0.2');
  const again = await fetch(`http://127.0.0.1:${sup.port}/update/apply`, { method: 'POST', headers: ADMIN });
  a.deepEqual(await again.json(),
    { error: 'already running 0.0.2, whose update failed: if it is not healthy, use Roll back (/recovery) to return to the previous version' });

  await stopChild(sup.child);
  sup = await spawnSupervisor(d.dir, env, /supervisor on/, ['--require', gh.preload]);
  const s2 = await waitFor(async () => { const x = await status(); return x.checkedAt && x; }, 'the startup poll after restart');
  a.equal(s2.apply.phase, 'failed', sup.log());
  a.equal(s2.autoSkipped, '0.0.2', 'kept: self-update.sh restarts the supervisor right after a run, before any by-hand rollback');

  // A rollback by hand to 0.0.1, then a restart: the failed run is no longer what runs, so it is not restored, and the
  // skip (auto.json, not the run record) still keeps auto-update off 0.0.2.
  await stopChild(sup.child);
  fs.writeFileSync(path.join(d.project, '.env'), 'SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
  sup = await spawnSupervisor(d.dir, env, /supervisor on/, ['--require', gh.preload]);
  const s3 = await waitFor(async () => { const x = await status(); return x.checkedAt && x; }, 'the startup poll after the rollback by hand');
  a.equal(s3.apply, null, sup.log());
  a.equal(s3.current, '0.0.1');
  a.equal(s3.autoSkipped, '0.0.2');
});

// --- The updaters at a full disk, with duplicate .env keys and with a killed supervisor (each failed before 0.6.3),
// driven with the stub docker above (makeDeploy/runScript). ---
const restoresOf = (d) => d.calls().filter((c) => / psql .*-c BEGIN /.test(c)).length;
/** KEY in .env as compose reads it: the last KEY= line wins (checked against docker compose 5.8.1). */
const composeEnv = (text, key) => { const m = [...text.matchAll(new RegExp('^' + key + '=(.*)$', 'gm'))]; return m.length ? m[m.length - 1][1] : null; };
const cleanDeploy = (d) => { const fs = require('fs'); try { fs.chmodSync(d.project, 0o755); } catch { /* gone */ } fs.rmSync(d.dir, { recursive: true, force: true }); };

t.test('a second Roll back does not restore the same pre-update dump again', () => {
  const d = makeDeploy(V1);
  try {
    let r = runScript('apply.sh', applyArgs('0.0.2'), d.env); a.equal(r.code, 0, r.all);
    r = runScript('rollback.sh', [], d.env); a.equal(r.code, 0, r.all);
    a.equal(restoresOf(d), 1);
    // Days later: another admin's /recovery tab, or "undo the last update" pressed again. 0.0.1 runs, the version the
    // backup was taken from: there is nothing to undo, and the dump predates everything written since the first rollback.
    r = runScript('rollback.sh', [], d.env);
    a.equal(restoresOf(d), 1, 'rollback.sh restored the same pre-0.0.2 dump a second time (exit ' + r.code + '):\n' + r.all);
    a.match(r.err, /^ERR there is no update to roll back/m, r.all);
  } finally { cleanDeploy(d); }
});

t.test('an apply that failed at the pull leaves no backup armed for Roll back', () => {
  const d = makeDeploy(V1);
  try {
    let r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_FAIL_RE: 'compose pull' });
    a.match(r.out, /PHASE rolled_back/); a.match(d.envFile(), /^CURRENT_VERSION=0\.0\.1$/m);
    // The dump is of the 0.0.1 database the install still runs; Roll back weeks later must not restore it.
    r = runScript('rollback.sh', [], d.env);
    a.equal(restoresOf(d), 0, 'Roll back after a failed pull restored a dump of the running database (every write since is lost):\n' + r.all);
  } finally { cleanDeploy(d); }
});

t.test('Roll back after ./setup.sh --update does not go back two releases to an older supervisor dump', () => {
  const fs = require('fs'), path = require('path');
  const d = makeDeploy('IMAGE_OWNER=mdmesh-app\nSERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nSUPERVISOR_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
  try {
    let r = runScript('apply.sh', applyArgs('0.0.2'), d.env); a.equal(r.code, 0, r.all);   // supervisor apply 0.0.1 → 0.0.2
    // ./setup.sh --update to 0.0.3 on this registry-owner clone (setup.sh's setenv; its dump goes to the host's
    // ./backups/pre-update-*.dump; /backups/latest is not touched).
    fs.writeFileSync(path.join(d.project, '.env'), d.envFile().replace(/^(SERVER|WEB|SUPERVISOR|CURRENT)_VERSION=.*$/gm, '$1_VERSION=0.0.3'));
    r = runScript('rollback.sh', [], d.env);
    a.equal(composeEnv(d.envFile(), 'CURRENT_VERSION'), '0.0.3',
      'Roll back from 0.0.3 went to ' + composeEnv(d.envFile(), 'CURRENT_VERSION') + ' with the dump taken before 0.0.2 (restores: '
      + restoresOf(d) + '):\n' + r.all);
    a.equal(restoresOf(d), 0);
    a.match(r.err, /^ERR backup \S+ undoes the update to 0\.0\.2, but \.env now names 0\.0\.3 \(\.\/setup\.sh changed the version since\)/m, r.all);
  } finally { cleanDeploy(d); }
});

t.test('apply.sh: the disk fills during the pull: "rolled_back" means .env names what runs', () => {
  const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
  try {
    const r = runScriptUnprivileged(d, 'apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_RO_RE: 'compose pull', STUB_FAIL_RE: 'compose pull' });
    require('fs').chmodSync(d.project, 0o755);
    a.match(r.out, /PHASE rolled_back/);
    a.equal(composeEnv(d.envFile(), 'SERVER_VERSION'), '0.0.1',
      'apply.sh said rolled_back, but .env pins 0.0.2 images that never ran (the next `docker compose up -d` '
      + 'starts them, with no health check or rollback around it):\n' + d.envFile() + r.all);
  } finally { cleanDeploy(d); }
});

t.test('apply.sh: the disk fills during a full rollback: the new images do not start on the restored old database', () => {
  const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
  try {
    const r = runScriptUnprivileged(d, 'apply.sh', applyArgs('0.0.2'),
      { ...d.env, STUB_FAIL_ONCE_RE: 'up -d --no-deps server caddy', STUB_RO_RE: 'psql .*-c BEGIN' });
    require('fs').chmodSync(d.project, 0o755);
    // The database is restored and .env can't be written: no `up` after the restore (it would start the 0.0.2 pins on the
    // 0.0.1 data), failed, and the ERR says what to do. .env and latest still name this update, so Roll back retries it.
    const calls = d.calls();
    a.equal(restoresOf(d), 1, r.all);
    a.equal(calls.slice(idx(calls, PSQL_RE) + 1).filter((c) => /^compose up /.test(c)).length, 0, calls.join('\n'));
    a.match(r.out, /PHASE failed/); a.doesNotMatch(r.out, /PHASE rolled_back/);
    a.match(r.err, /^ERR .*If the disk is full: free space outside \/backups.*then Roll back from \/recovery/m, r.all);
  } finally { cleanDeploy(d); }
});

// A by-hand restore (docs/UPGRADING.md "Restoring by hand": copy the snapshot's versions into .env) pasted at the end:
// compose runs the last lines (0.0.1); the first ones still name the failed 0.0.2.
const dupEnv = () => { const pin = (v) => v + '@sha256:' + 'a'.repeat(64);
  return `SERVER_VERSION=${pin('0.0.2')}\nWEB_VERSION=${pin('0.0.2')}\nCURRENT_VERSION=0.0.2\n`
    + 'SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n'; };
t.test('lib.js envValue: duplicate keys: the supervisor reports the version compose runs', () => {
  a.equal(envValue(dupEnv(), 'CURRENT_VERSION'), composeEnv(dupEnv(), 'CURRENT_VERSION'),
    'lib.js envValue reads the first CURRENT_VERSION (0.0.2), compose the last (0.0.1): the console says the failed 0.0.2 '
    + 'runs and refuses to apply it again ("already running")');
});
t.test('rollback.sh: duplicate keys: restores the version compose ran, not the first line', () => {
  const d = makeDeploy(dupEnv());
  try {
    // A fix release 0.0.3 is applied; its recreate fails, so apply.sh rolls back.
    const r = runScript('apply.sh', applyArgs('0.0.3'), { ...d.env, STUB_FAIL_ONCE_RE: 'up -d --no-deps server caddy' });
    a.match(r.out, /PHASE rolled_back/, r.all);
    a.equal(composeEnv(d.envFile(), 'SERVER_VERSION'), '0.0.1',
      'the rollback put back the first-line 0.0.2 (the failed release) over the dump of 0.0.1\'s database:\n' + d.envFile());
  } finally { cleanDeploy(d); }
});

t.test('server.js: a supervisor killed mid-pull leaves a record; the restarted one does not report the new version as running',
  { timeout: 20000 }, async (tt) => {
    const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
    let sup = null;
    tt.after(async () => { await stopChild(sup && sup.child); cleanDeploy(d); });
    // docker restart supervisor / setup.sh's `up -d --build` recreating it / pg-upgrade-18.sh's `compose stop`, mid-pull.
    const r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_KILL_RE: 'compose pull' });
    a.equal(r.code, null, 'apply.sh was killed: ' + r.all);
    a.equal(d.envFile(), 'SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n', '.env is written only just before `up`');
    a.ok(!require('fs').existsSync(require('path').join(d.backups, 'latest')), 'latest is armed only just before `up`');
    sup = await spawnSupervisor(d.dir, { ...d.env, APPLY_SUPPORTED: '1', CURRENT_VERSION: '0.0.1' }, /supervisor on/);
    const s = await sup.status();
    a.ok(s.current !== '0.0.2' || (s.apply && s.apply.phase !== 'done' && s.apply.phase !== null),
      'the restarted supervisor reports current 0.0.2 with no apply on record (apply: ' + JSON.stringify(s.apply) + ')');
  });

// --- Roll back restores only the backup of the last one-click update, once, and only while .env still names the
// update it undoes (the snapshot's UPDATED_TO). apply.sh arms /backups/latest just before `up`. ---
const V0 = 'SERVER_VERSION=0.0.0\nWEB_VERSION=0.0.0\nCURRENT_VERSION=0.0.0\n';
// The backup of the update to 0.0.1 (one-click too), still armed when the update to 0.0.2 starts.
const armOlder = (d) => armBackup(d, V0, '0.0.1', '-- the older dump\nSELECT 1;\n-- PostgreSQL database dump complete\n', '20200101-000000');

t.test('after an update whose restore failed, or that was killed after `up`, Roll back restores that update\'s dump', () => {
  const fs = require('fs'), path = require('path');
  for (const knob of [{ STUB_CURL_FAIL: '1', HEALTH_TIMEOUT: '0', STUB_PSQL_FAIL: '1' }, { STUB_KILL_RE: 'compose up -d --no-deps' }]) {
    const d = makeDeploy(V1);
    try {
      armOlder(d);
      let r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, ...knob });
      a.doesNotMatch(r.out, /PHASE (rolled_back|done)/, r.all);
      r = runScript('rollback.sh', [], d.env);
      a.equal(r.code, 0, JSON.stringify(knob) + '\n' + r.all);
      a.match(fs.readFileSync(d.log + '.stdin', 'utf8'), /^-- stub dump$/m, 'the dump the update to 0.0.2 took');
      a.equal(d.envFile(), V1);
      a.ok(!fs.existsSync(path.join(d.backups, 'latest')), 'a used backup is not armed again');
    } finally { cleanDeploy(d); }
  }
});

t.test('once an update rolled back by itself, its dump is used: Roll back is refused, the update before is not undone', () => {
  const fs = require('fs'), path = require('path');
  const d = makeDeploy(V1);
  try {
    armOlder(d);
    let r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_FAIL_ONCE_RE: 'up -d --no-deps server caddy' });
    a.match(r.out, /PHASE rolled_back/, r.all);
    a.ok(!fs.existsSync(path.join(d.backups, 'latest')), 'latest is removed once its dump is restored');
    r = runScript('rollback.sh', [], d.env);
    a.equal(restoresOf(d), 1, r.all);
    a.match(r.err, /^ERR there is no update to roll back/m, r.all);
    a.equal(d.envFile(), V1);
  } finally { cleanDeploy(d); }
});

t.test('once an update rolled back by itself but could not start the old server, Roll back is refused, not failed: its dump is used', () => {
  const d = makeDeploy(V1);
  try {
    let r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_FAIL_RE: 'up -d --no-deps server caddy' });
    a.match(r.out, /PHASE failed/, r.all);
    a.match(r.err, /^ERR could not start the old server/m, r.all);
    r = runScript('rollback.sh', [], d.env);
    a.equal(r.code, 75, r.all);
    a.doesNotMatch(r.out, /PHASE/, r.all);
    a.match(r.err, /^ERR there is no update to roll back/m, r.all);
    // The next step is to start the old server. Restoring by hand would pick the update before's backup (its
    // UPDATED_TO is the version .env names now) and lose what was written since.
    a.match(r.err, /restore no backup.*'docker compose up -d server caddy'/, r.all);
    a.doesNotMatch(r.err, /Restoring by hand/, r.all);
    a.equal(restoresOf(d), 1, 'only apply.sh\'s own restore');
    a.match(runScript('rollback.sh', ['--check'], d.env).out, /^NO there is no update to roll back/m);
  } finally { cleanDeploy(d); }
});

// A stalled `up` ends within its limit (UPD_*_LIMIT, here 2 s) with a message, in an update's recreate and in both
// rollbacks, and leaves the update lock free.
const HANG_UP = { STUB_HANG_RE: '^compose up -d --no-deps', UPD_UP_LIMIT: '2', UPD_PULL_LIMIT: '2' };
const OLD_SERVER_LATE = /^ERR could not start the old server \(it did not start within 2s; see the log above\)/m;
t.test('apply.sh: a recreate that never ends rolls back, a start of the old server that never ends fails, and the lock is free at once', () => {
  const d = makeDeploy(V1);
  try {
    let r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, ...HANG_UP });
    a.equal(r.code, 1, r.all);
    a.match(r.err, /^ERR recreate did not finish within 2s$/m, r.all);
    a.equal(restoresOf(d), 1, r.all);
    a.match(r.err, OLD_SERVER_LATE, r.all);
    a.match(r.out, /PHASE failed/); a.doesNotMatch(r.out, /PHASE rolled_back/);
    // At once: refused because apply.sh used the backup, not by the lock (busybox timeout's watcher would hold it 30 s).
    r = runScript('rollback.sh', [], d.env);
    a.equal(r.code, 75, r.all);
    a.match(r.err, /^ERR there is no update to roll back/m, r.all);
  } finally { cleanDeploy(d); }
});
t.test('rollback.sh: a start of the old server that never ends fails within its limit', () => {
  const d = rollbackDeploy();
  try {
    const r = runScript('rollback.sh', [], { ...d.env, ...HANG_UP });
    a.equal(r.code, 1, r.all);
    a.equal(restoresOf(d), 1, r.all);
    a.match(r.out, /PHASE failed/, r.all);
    a.match(r.err, OLD_SERVER_LATE, r.all);
  } finally { cleanDeploy(d); }
});

t.test('once a rollback restored the database but the old server stays unhealthy, the message and the docs say to start it, not restore a backup', () => {
  const fs = require('fs'), path = require('path');
  for (const script of ['apply.sh', 'rollback.sh']) {
    const d = makeDeploy(V1);
    try {
      if (script === 'rollback.sh') { const r0 = runScript('apply.sh', applyArgs('0.0.2'), d.env); a.equal(r0.code, 0, r0.all); }
      let r = runScript(script, script === 'apply.sh' ? applyArgs('0.0.2') : [], { ...d.env, STUB_CURL_FAIL: '1', HEALTH_TIMEOUT: '0' });
      a.match(r.out, /PHASE failed/, r.all);
      a.equal(restoresOf(d), 1, r.all);
      a.match(r.err, /^ERR still unhealthy after the rollback \(0s\); \.env names the old versions and the database is restored, so restore no backup: .*'docker compose logs server'/m, r.all);
      r = runScript('rollback.sh', [], d.env);
      a.equal(r.code, 75, r.all);
      a.doesNotMatch(r.err, /Restoring by hand/, r.all);
    } finally { cleanDeploy(d); }
  }
  const doc = fs.readFileSync(path.join(__dirname, '..', 'docs', 'UPGRADING.md'), 'utf8').split('### Restoring by hand')[1]
    .split(/\n#{2,3} /)[0];
  a.match(doc, /could not start the old server/);
  a.match(doc, /still unhealthy after the rollback/);
});

t.test('a failed .env write at the recreate does not say nothing was changed: Roll back may no longer undo the update before', () => {
  const d = makeDeploy(V1);
  try {
    armOlder(d);
    const r = runScriptUnprivileged(d, 'apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_RO_RE: 'image inspect' });   // the disk fills at the digest check
    require('fs').chmodSync(d.project, 0o755);
    a.match(r.out, /PHASE failed/, r.all);
    a.equal(d.envFile(), V1);
    // `latest` already names this update, so the button no longer undoes the one to 0.0.1 (refused: safe).
    a.match(runScript('rollback.sh', ['--check'], d.env).out, /^NO backup \S+ undoes the update to 0\.0\.2/m);
    a.match(r.err, /^ERR could not write \.env or \/backups\/latest, so the update did not start, and Roll back may no longer undo the update before: see Restoring by hand/m, r.all);
  } finally { cleanDeploy(d); }
});

t.test('"Restoring by hand" picks the newest backup whose UPDATED_TO is the running version (an update tried twice)', () => {
  const fs = require('fs'), path = require('path');
  const d = makeDeploy(V1);
  try {
    let r = runScript('apply.sh', applyArgs('0.0.2'), { ...d.env, STUB_FAIL_RE: 'compose pull' });   // the download fails
    a.match(r.out, /PHASE rolled_back/);
    for (const f of fs.readdirSync(d.backups)) {   // that attempt, an hour earlier
      const to = path.join(d.backups, f.replace(/^\d{8}-\d{6}/, '20200101-000000'));
      fs.renameSync(path.join(d.backups, f), to); fs.utimesSync(to, new Date(Date.now() - 3600e3), new Date(Date.now() - 3600e3));
    }
    r = runScript('apply.sh', applyArgs('0.0.2'), d.env); a.equal(r.code, 0, r.all);   // Update again: done
    // The doc's listing (newest first) on these backups, and its rule for picking one.
    const doc = fs.readFileSync(path.join(__dirname, '..', 'docs', 'UPGRADING.md'), 'utf8').split('### Restoring by hand')[1];
    const list = cp.spawnSync('sh', ['-c', doc.match(/sh -c '(cd \/backups && [^']*)'/)[1].replace('/backups', d.backups)],
      { encoding: 'utf8' }).stdout.split('\n');
    const now = composeEnv(d.envFile(), 'SERVER_VERSION');
    a.equal(list.filter((l) => l.includes(' UPDATED_TO=' + now + ' ')).length, 2, list.join('\n'));
    a.match(doc, /Pick the newest one whose\s+`UPDATED_TO` equals the `SERVER_VERSION` that runs now/);
    a.equal(list.find((l) => l.includes(' UPDATED_TO=' + now + ' ')).split(':')[0],
      fs.readFileSync(path.join(d.backups, 'latest'), 'utf8').trim(), 'the newest one is the update in place');
  } finally { cleanDeploy(d); }
});

t.test('rollback.sh refuses before anything stops (exit 75, no phase, like the lock): nothing to roll back, an incomplete backup, one from before 0.6.3, another version in .env; --check says why', () => {
  const fs = require('fs'), path = require('path');
  const file = (d, ext) => path.join(d.backups, '20260927-120000' + ext);
  for (const [spoil, re] of [[(d) => fs.rmSync(path.join(d.backups, 'latest')), /there is no update to roll back/],
    [(d) => fs.rmSync(file(d, '.env')), /backup 20260927-120000 is incomplete/],
    [(d) => fs.rmSync(file(d, '.sql')), /backup 20260927-120000 is incomplete/],
    [(d) => fs.writeFileSync(file(d, '.sql'), ''), /backup 20260927-120000 is incomplete/],
    [(d) => armBackup(d, V1, null), /backup 20260927-120000 was taken before 0\.6\.3 .*Restoring by hand/],
    [(d) => armBackup(d, V1, '0.0.3'), /backup 20260927-120000 undoes the update to 0\.0\.3, but \.env now names 0\.0\.2/]]) {
    const d = rollbackDeploy();
    try {
      spoil(d);
      const before = d.envFile();
      let r = runScript('rollback.sh', [], d.env);
      a.equal(r.code, 75, r.all);
      a.match(r.err, new RegExp('^ERR ' + re.source, 'm'), r.all);
      a.doesNotMatch(r.out, /PHASE/, 'a refusal is no phase of a Roll back: ' + r.out);
      a.deepEqual(d.calls(), [], 'nothing was stopped or restored');
      a.equal(d.envFile(), before);
      r = runScript('rollback.sh', ['--check'], d.env);
      a.equal(r.code, 1, r.all);
      a.match(r.out, new RegExp('^NO ' + re.source, 'm'), r.all);
    } finally { cleanDeploy(d); }
  }
});

t.test('rollback.sh --check: the version Roll back goes to, from which, and when the backup was taken; no lock, no change', () => {
  const fs = require('fs'), path = require('path');
  const d = rollbackDeploy();
  try {
    const files = fs.readdirSync(d.backups).sort();
    const r = runLocked(d, 'rollback.sh', ['--check']);   // answers while ./setup.sh runs, say
    const takenAt = Math.floor(fs.statSync(path.join(d.backups, '20260927-120000.sql')).mtimeMs / 1000);
    a.equal(r.status, 0, r.stdout + r.stderr);
    a.equal(r.stdout, `OK 0.0.1 0.0.2 ${takenAt}\n`);
    a.deepEqual(d.calls(), []);
    a.deepEqual(fs.readdirSync(d.backups).sort(), files);
  } finally { cleanDeploy(d); }
});

// --- One updater at a time (updater.sh update_lock): another holder of the install's .update.lock (a ./setup.sh, a
// Roll back) makes apply.sh and rollback.sh stop at once with exit 75, before they touch anything. ---
// runLocked: runs the script while the holder has the lock on its own open of the lock file (fd 8), as setup.sh does,
// and keeps it while the script runs.
const runLocked = (d, script, args) => cp.spawnSync('bash', ['-c', 'exec 8<>"$1/.update.lock" && flock -n 8 && shift && exec bash "$@"', '_',
  d.project, require('path').join(__dirname, script), ...args], { env: d.env, encoding: 'utf8', timeout: 30000 });
t.test('apply.sh and rollback.sh: another updater holds the install: exit 75, nothing changed', () => {
  for (const [script, args] of [['apply.sh', applyArgs('0.0.3')], ['rollback.sh', []]]) {
    const d = rollbackDeploy();
    try {
      const before = d.envFile(), files = require('fs').readdirSync(d.backups).sort();
      const r = runLocked(d, script, args);
      a.equal(r.status, 75, `${script}: ${r.stdout}${r.stderr}`);
      a.doesNotMatch(r.stdout, /PHASE/, 'a refusal is no phase of an update: ' + r.stdout);
      a.match(r.stderr, /^ERR Another update, Roll back or \.\/setup\.sh is running in this install; nothing was changed\./m);
      a.deepEqual(d.calls(), [], `${script} ran docker`);
      a.equal(d.envFile(), before);
      a.deepEqual(require('fs').readdirSync(d.backups).sort(), files, `${script} wrote a backup`);
    } finally { cleanDeploy(d); }
  }
});

t.test('apply.sh and rollback.sh: a lock that cannot be taken at all is a failure with its reason, not "another updater"', () => {
  for (const [script, args] of [['apply.sh', applyArgs('0.0.3')], ['rollback.sh', []]]) {
    const d = rollbackDeploy();
    try {
      const before = d.envFile();
      require('fs').writeFileSync(require('path').join(d.project, '.update.lock'), '', { mode: 0 });   // can't be opened
      const r = runScriptUnprivileged(d, script, args, d.env);
      a.equal(r.code, 1, `${script}: ${r.all}`);
      a.match(r.out, /PHASE failed/);
      a.doesNotMatch(r.err, /Another update/, r.all);
      a.match(r.err, /^ERR could not open .*\/\.update\.lock \(see the line above\): nothing was changed\./m, r.all);
      a.deepEqual(d.calls(), [], `${script} ran docker`);
      a.equal(d.envFile(), before);
    } finally { cleanDeploy(d); }
  }
});

t.test('update_lock: fd 9 is the install\'s .update.lock, a regular file opened read-write (an exclusive flock on NFS needs it)', () => {
  const d = makeDeploy('');
  try {
    const r = cp.spawnSync('bash', ['-c', 'source "$1" && update_lock "$2" && readlink /proc/self/fd/9 && grep ^flags: /proc/self/fdinfo/9', '_',
      require('path').join(__dirname, 'updater.sh'), d.project], { encoding: 'utf8' });
    const [file, flags] = r.stdout.trim().split('\n');
    a.equal(file, require('path').join(d.project, '.update.lock'), r.stdout + r.stderr);
    a.ok(require('fs').statSync(file).isFile());
    a.equal(parseInt(flags.split(/\s+/)[1], 8) & 3, 2, 'O_RDWR: ' + flags);
  } finally { cleanDeploy(d); }
});

// Runs update_lock on the deploy as the given user (spawnSync options), then prints fd 9's open flags and whether a
// second open of the file (fd 8, in a subshell) can take the lock while fd 9 holds it.
const lockAs = (d, as = {}) => cp.spawnSync('bash', ['-c',
  'umask 077 && source "$1" && update_lock "$2" && grep ^flags: /proc/self/fdinfo/9 && (exec 8<"$2/.update.lock"; flock -n 8; echo "second=$?")',
  '_', require('path').join(__dirname, 'updater.sh'), d.project], { encoding: 'utf8', ...as });

t.test('update_lock run as root gives the lock file to the install\'s owner, who then opens it read-write and locks it',
  { skip: process.getuid() !== 0 && 'needs root, as the supervisor and CI run it' }, () => {
  const fs = require('fs'), path = require('path');
  const nobody = { uid: 65534, gid: 65534 };
  for (const before of ['none', 'root 600']) {   // made now, or left by root before this
    const d = makeDeploy('');
    try {
      const f = path.join(d.project, '.update.lock');
      cp.execFileSync('chown', ['-R', '65534:65534', d.dir]);
      if (before !== 'none') { fs.writeFileSync(f, ''); fs.chownSync(f, 0, 0); fs.chmodSync(f, 0o600); }
      const root = lockAs(d);
      a.equal(root.status, 0, before + ': ' + root.stdout + root.stderr);
      const st = fs.statSync(f);
      a.deepEqual([st.uid, st.gid], [65534, 65534], before);
      const own = lockAs(d, nobody);
      a.equal(own.status, 0, before + ': ' + own.stdout + own.stderr);
      a.equal(parseInt(own.stdout.split('\n')[0].split(/\s+/)[1], 8) & 3, 2, 'O_RDWR: ' + own.stdout);
      a.match(own.stdout, /^second=1$/m, own.stdout + own.stderr);
    } finally { cleanDeploy(d); }
  }
});

t.test('update_lock: a lock file this user can\'t write stops with what to do, and nothing was changed', () => {
  const fs = require('fs'), path = require('path');
  const d = makeDeploy('');
  try {
    const f = path.join(d.project, '.update.lock'), as = {};
    fs.writeFileSync(f, '');
    if (process.getuid() === 0) {   // as in CI: root's lock, and the script runs as nobody
      cp.execFileSync('chown', ['-R', '65534:65534', d.dir]); fs.chownSync(f, 0, 0); fs.chmodSync(f, 0o644);
      Object.assign(as, { uid: 65534, gid: 65534 });
    } else fs.chmodSync(f, 0o444);
    const r = lockAs(d, as);
    a.equal(r.status, 1, r.stdout + r.stderr);
    const fix = as.uid ? / Give it to this user \(sudo chown 65534 \S+\)/ : / Make it writable \(chmod 600 \S+\)/;
    a.match(r.stderr, new RegExp(String.raw`^ERR could not open \S+/\.update\.lock \(see the line above\): nothing was changed\.` +
      fix.source + String.raw`, then try again\.$`, 'm'), r.stderr);
  } finally { cleanDeploy(d); }
});

t.test('update_lock refuses a lock file that is a link, and as root gives nothing away through one', () => {
  const fs = require('fs'), path = require('path');
  const root = process.getuid() === 0;
  for (const kind of root ? ['symlink', 'hard link'] : ['symlink']) {
    const d = makeDeploy('');
    try {
      const f = path.join(d.project, '.update.lock'), other = path.join(d.dir, 'someone-elses');
      fs.writeFileSync(other, 'x', { mode: 0o600 });
      if (root) cp.execFileSync('chown', ['-R', '65534:65534', d.project]);   // as in CI: root's file, nobody's install
      if (kind === 'symlink') fs.symlinkSync(other, f); else fs.linkSync(other, f);
      const before = fs.statSync(other);
      const r = lockAs(d);
      a.equal(r.status, 1, kind + ': ' + r.stdout + r.stderr);
      a.match(r.stderr, /^ERR \S+\/\.update\.lock is a (symbolic )?link, not a file: nothing was changed\. Remove it, then try again\.$/m, r.stderr);
      const after = fs.statSync(other);
      a.deepEqual([after.uid, after.gid, after.mode], [before.uid, before.gid, before.mode], kind);
    } finally { cleanDeploy(d); }
  }
});

t.test('rollback.sh: a file system without locks (ENOLCK) runs unlocked with a warning, as before the lock; another flock error still fails', () => {
  // What busybox and util-linux flock print and return for ENOLCK and EBADF (seen with a seccomp filter on flock(2)),
  // translated unless LC_ALL=C.
  const flock = (who, rc, msg) => `#!/bin/sh\n[ "$LC_ALL" = C ] || exit 3\necho "flock: ${who}: ${msg}" >&2\nexit ${rc}\n`;
  for (const [stub, ok] of [[flock('', 1, 'No locks available'), true], [flock('9', 71, 'No locks available'), true],
    [flock('9', 65, 'Bad file descriptor'), false]]) {
    const d = rollbackDeploy();
    try {
      require('fs').writeFileSync(require('path').join(d.env.PATH.split(':')[0], 'flock'), stub, { mode: 0o755 });
      const r = runScript('rollback.sh', [], d.env);
      if (ok) {
        a.equal(r.code, 0, r.all);
        a.match(r.err, /^WARNING: this file system doesn't support locks \(.*\); running without the update lock\.$/m, r.all);
        a.match(d.envFile(), /^SERVER_VERSION=0\.0\.1$/m, 'it rolled back');
      } else {
        a.equal(r.code, 1, r.all);
        a.match(r.out, /PHASE failed/);
        a.match(r.err, /^ERR could not lock the install directory .*\(flock: 9: Bad file descriptor\): nothing was changed/m, r.all);
        a.deepEqual(d.calls(), [], r.all);
      }
    } finally { cleanDeploy(d); }
  }
});

/** recovery.html in a vm (recovery-vm.js, which tests/rollback-e2e runs on a real stack's page too). */
const recoveryVm = (status, onRollback) => require('./recovery-vm')
  .recoveryVm(require('fs').readFileSync(require('path').join(__dirname, 'recovery.html'), 'utf8'), status, onRollback);

t.test('recovery.html: a refused Roll back leaves the button usable and gives the reason', async () => {
  let status = { current: '0.0.2', apply: null, refused: null };
  // The supervisor answers 202, and rollback.sh then refuses: no record, only `refused`.
  const { el, settle } = recoveryVm(() => status, () => {
    status = { ...status, refused: { reason: 'The backup is from 0.6.2.', trigger: 'rollback', at: Date.now() } };
  });
  await settle();
  el('rb').onclick.call(el('rb'));
  await settle();
  a.equal(el('rb').disabled, false, 'the Roll back button stays disabled after a refused Roll back');
  a.equal(el('rbmsg').textContent, 'The Roll back didn’t start: The backup is from 0.6.2.');
  a.match(el('status').innerHTML, /Not started.*The Roll back didn’t start: The backup is from 0\.6\.2\./);
});

t.test('recovery.html: a Roll back reads as a Roll back, running, worked or failed; an update as an update', async () => {
  // A Roll back as the console's tests have it (checked against the real records above). An update's own rollback
  // keeps its trigger.
  const up = { fromVersion: '0.6.0', toVersion: '0.6.1', trigger: 'manual', startedAt: 1, error: null };
  const cases = [
    [ROLLBACK.running.apply, 'Roll back in progress', /^<div class="row"><span class=""><span class="spin"><\/span> Rolling back…<\/span>.*0\.6\.1</],
    [ROLLBACK.worked.apply, 'Last Roll back', /^<div class="row"><span class="ok">Rolled back<\/span>.*0\.6\.1 → 0\.6\.0/],
    [ROLLBACK.failed.apply, 'Last Roll back',
      /^<div class="row"><span class="err">Roll back failed<\/span><span class="mono">0\.6\.1<\/span>.*database restore failed: see \/backups\//],
    [{ ...up, phase: 'pull', finishedAt: null }, 'Update in progress', /Downloading new images….*0\.6\.0 → 0\.6\.1/],
    [{ ...up, phase: 'done', finishedAt: 2 }, 'Last update', /^<div class="row"><span class="ok">Update complete<\/span>/],
    [{ ...up, trigger: 'auto', phase: 'rolled_back', finishedAt: 2 }, 'Last update', /^<div class="row"><span class="err">Rolled back — update failed<\/span>.*0\.6\.0 → 0\.6\.1/],
    [{ ...up, phase: 'failed', finishedAt: 2 }, 'Last update', /^<div class="row"><span class="err">Update failed<\/span>/],
  ];
  for (const [apply, title, line] of cases) {
    const { el, settle } = recoveryVm(() => ({ current: '0.6.0', apply, refused: null }));
    await settle();
    const what = JSON.stringify(apply);
    a.equal(el('applytitle').textContent, title, what);
    a.match(el('apply').innerHTML, line, what);
    if (apply.trigger === 'rollback') a.doesNotMatch(el('apply').innerHTML, /[Uu]pdate/, what);
  }
});

t.test('recovery.html on the public view: the run\'s progress, no rows the answer lacks, how to see the rest; a typed token '
  + 'is sent, and said to be refused when the answer stays public', async () => {
  const apply = { phase: 'pull', trigger: 'auto', startedAt: 1, finishedAt: null, fromVersion: '0.6.0', toVersion: '0.6.1' };
  const pub = { view: 'public', applySupported: true, current: '0.6.0', apply };
  const { el, settle, fetches, tick } = recoveryVm(() => pub);
  await settle();
  a.match(el('apply').innerHTML, /Downloading new images….*0\.6\.0 → 0\.6\.1/);
  a.match(el('status').innerHTML, /Current version.*0\.6\.0/);
  a.doesNotMatch(el('status').innerHTML, /Latest available|Update available|Automatic updates|Last checked/,
    'no row for a field the public view leaves out ("Update available: no" would be false)');
  a.match(el('status').innerHTML, /Enter the recovery token, or sign in to the console, to see versions and errors\./);
  a.equal((fetches[0][1] || {}).headers, undefined, 'no token typed, none sent');
  el('tok').value = ' tok123 ';
  tick();
  await settle();
  a.deepEqual(fetches.at(-1), ['/update/status', { headers: { 'X-Recovery-Token': 'tok123' } }]);
  a.match(el('status').innerHTML, /The recovery token was not accepted\./);

  // Native hides the token field: only signing in helps. A run without versions shows none, not "?".
  const native = recoveryVm(() => ({ ...pub, applySupported: false, apply: { ...apply, fromVersion: undefined, toVersion: undefined } }));
  await native.settle();
  a.match(native.el('status').innerHTML, /<span class="note">Sign in to the console to see versions and errors\./);
  a.doesNotMatch(native.el('apply').innerHTML, /\?|mono/);
});

t.test('refusal: an exit 75 is never a failed run, whatever the reason or trigger; any other exit is no refusal', () => {
  const before = { phase: 'done', toVersion: '0.0.2' };
  for (const prev of [before, null]) {
    for (const trigger of ['manual', 'auto', 'rollback']) {
      for (const error of ['Another update is running.', 'The backup is from 0.6.2.', 'There is no backup to roll back to.', null]) {
        const r = refusal(75, { phase: trigger === 'rollback' ? 'rollback' : 'authorizing', trigger, error }, prev, 7);
        a.equal(r.apply, prev);
        a.deepEqual(r.refused, { reason: error || 'Nothing was started.', trigger, at: 7 });
      }
    }
  }
  for (const code of [0, 1, 2, 74, 76, null]) a.equal(refusal(code, { phase: 'pull', trigger: 'auto', error: 'x' }, before), null);
});

t.test('rollback.sh: no dump and a .env it cannot write: says nothing was changed, not that the database was restored', () => {
  const fs = require('fs'), path = require('path');
  const d = rollbackDeploy();
  try {
    fs.rmSync(path.join(d.backups, '20260927-120000.sql'));
    fs.writeFileSync(path.join(d.project, '.update.lock'), '');   // made by an earlier updater, before the disk filled
    fs.chmodSync(d.project, 0o555);   // a full disk: sed -i can't write its temp file
    const r = runScriptUnprivileged(d, 'rollback.sh', [], d.env);
    fs.chmodSync(d.project, 0o755);
    a.equal(r.code, 75, r.all);   // refused: nothing was started
    a.doesNotMatch(r.out, /PHASE/);
    a.deepEqual(d.calls(), [], 'no stop, no restore, no up:\n' + r.all);
    a.doesNotMatch(r.err, /database is restored|server stays stopped/, r.all);
    // Refused as an incomplete backup, before it stops anything or writes .env.
    a.match(r.err, /^ERR backup \S+ is incomplete .*so nothing was changed/m, r.all);
  } finally { cleanDeploy(d); }
});

/** An install that auto-updates to a verified 0.0.2 while another updater (a ./setup.sh still running, say) holds it all
 *  through, so every apply.sh and rollback.sh run is refused (75). Polls every 72 s, past the end of the tests, so
 *  RETRY_MS is 7.2 s. `rollbackWait`: a shell command each Roll back runs first (a slow one). */
const HELD_RETRY = 7200;
async function heldAutoUpdate(tt, rollbackWait = null) {
  const fs = require('fs'), path = require('path');
  const d = makeDeploy('SERVER_VERSION=0.0.1\nWEB_VERSION=0.0.1\nCURRENT_VERSION=0.0.1\n');
  let gh = null, sup = null, authz = null, holder = null;
  tt.after(async () => {
    await stopChild(sup && sup.child); await stopChild(holder); if (gh) await gh.close(); if (authz) await authz.close();
    fs.rmSync(d.dir, { recursive: true, force: true });
  });
  holder = cp.spawn('bash', ['-c', 'exec 8<>"$1/.update.lock" && flock -n 8 && echo held && exec cat', '_', d.project], { stdio: ['pipe', 'pipe', 'ignore'] });
  await new Promise((res, rej) => { holder.stdout.once('data', res); holder.once('exit', rej); });
  gh = await fakeGitHub(d.dir, { version: '0.0.2' });
  authz = await fakeAuthz();
  fs.writeFileSync(path.join(d.dir, 'recovery.token'), 'tok123');
  const PATH = rollbackWait ? slowBash(d.dir, d.env.PATH, '*/rollback.sh', rollbackWait) : d.env.PATH;
  sup = await spawnSupervisor(d.dir, { ...d.env, ...gh.env, PATH, APPLY_SUPPORTED: '1', AUTO_UPDATE: '1', POLL_INTERVAL_HOURS: '0.02',
    SERVER_BASE: authz.base }, /supervisor on/, ['--require', gh.preload]);
  return { d, sup, gh,
    status: async () => sup.status(),
    autos: () => (sup.log().match(/\[auto\] verified update 0\.0\.2 → self-applying/g) || []).length,
    rollback: () => fetch(`http://127.0.0.1:${sup.port}/update/rollback`, { method: 'POST',
      headers: { 'X-MDMesh-Console': '1', 'X-Recovery-Token': 'tok123' } }) };
}

t.test('auto-update: apply.sh exiting 75 is spawned once until RETRY_MS, the version is not skipped, and GitHub is not polled again; a manual Update in the wait adds no second retry',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 60000 }, async (tt) => {
    const fs = require('fs'), path = require('path');
    const { d, sup, gh, status, autos, rollback } = await heldAutoUpdate(tt);
    const RETRY = HELD_RETRY;
    const pause = (ms) => new Promise((r) => setTimeout(r, ms));

    // A refusal changed nothing: it is no failed update (the console would send the operator to Roll back). The record
    // stays the one before it (none here), and `refused` says why nothing started.
    const s1 = await waitFor(async () => { const x = await status(); return x.refused && x; }, 'the first auto-apply');
    const polls = gh.hits.releases;
    a.equal(autos(), 1, sup.log());
    a.notEqual(s1.apply && s1.apply.phase, 'failed', 'a held lock is shown as a failed update: ' + JSON.stringify(s1.apply));
    a.equal(s1.apply, null);
    a.equal(s1.refused.trigger, 'auto');
    a.match(s1.refused.reason, /^Another update, Roll back or \.\/setup\.sh is running in this install/);
    a.equal(s1.autoSkipped, null, 'a held lock is not a failed version');
    a.deepEqual(d.calls(), [], 'nothing changed');
    await pause(1000);
    a.equal(autos(), 1, 'apply.sh is not spawned again before RETRY_MS:\n' + sup.log());

    // A manual Update in the wait: also 75, and no second retry chain.
    a.equal((await fetch(`http://127.0.0.1:${sup.port}/update/apply`, { method: 'POST', headers: ADMIN })).status, 202);
    const s2 = await waitFor(async () => { const x = await status(); return x.refused && x.refused.trigger === 'manual' && x; }, 'the manual apply');
    const manualEnd = Date.now();
    a.equal(s2.apply, null, 'the refused manual Update leaves no record: ' + JSON.stringify(s2.apply));
    await waitFor(async () => autos() === 2, 'the retry after RETRY_MS', RETRY + 5000);
    // A second timer from the manual Update would self-apply again RETRY after it ended; the one wait does so only
    // RETRY after the retry above.
    await pause(Math.max(0, manualEnd + RETRY + 2000 - Date.now()));
    a.equal(autos(), 2, 'one wait at a time:\n' + sup.log());
    a.equal(gh.hits.releases, polls, 'GitHub is not polled again after a 75');
    a.equal((await status()).autoSkipped, null);
    const auto = path.join(d.dir, 'auto.json');
    a.equal(fs.existsSync(auto) ? JSON.parse(fs.readFileSync(auto, 'utf8')).skipVersion ?? null : null, null);

    // Roll back from /recovery, refused the same way: no failed record either.
    a.equal((await rollback()).status, 202);
    const s3 = await waitFor(async () => { const x = await status(); return x.refused && x.refused.trigger === 'rollback' && x; }, 'the refused Roll back');
    a.equal(s3.apply, null, JSON.stringify(s3.apply));
    a.deepEqual(d.calls(), [], 'nothing changed');
  });

t.test('auto-update: a retry that falls due during a Roll back waits again, so a refused Roll back does not lose it',
  { skip: !HAS_MINISIGN && 'minisign not installed', timeout: 60000 }, async (tt) => {
    // The Roll back runs from before the retry falls due until after it, then is refused too.
    const { sup, status, autos, rollback } = await heldAutoUpdate(tt, 'sleep 10');
    await waitFor(async () => { const x = await status(); return x.refused && x; }, 'the first auto-apply');
    const refusedAt = Date.now();
    a.equal((await rollback()).status, 202);
    await waitFor(async () => { const x = await status(); return x.refused && x.refused.trigger === 'rollback'; }, 'the refused Roll back', 20000);
    a.equal(autos(), 1, sup.log());
    // The retry comes one more RETRY_MS later, not at the next poll (72 s).
    await waitFor(async () => autos() === 2, 'the retry', Math.max(0, refusedAt + 2 * HELD_RETRY + 5000 - Date.now()));
  });

// --- self-update.sh: the supervisor moves to the pin an update left, through a helper container. ---
const SU_PIN = 'SUPERVISOR_VERSION=0.0.2@sha256:new\n';
const SU_NEW = 'ghcr.io/mdmesh-app/mdmesh-supervisor:0.0.2@sha256:new';
const suDeploy = (env = {}, envText = SU_PIN) => {
  const d = makeDeploy(envText);
  Object.assign(d.env, { COMPOSE_PROJECT_NAME: 'mdmesh', SU_SETTLE: '0', SU_LOCK_POLL: '1' }, env);
  d.record = () => { try { return JSON.parse(require('fs').readFileSync(require('path').join(d.backups, 'supervisor-update.json'), 'utf8')); } catch { return null; } };
  d.helperLog = () => require('fs').readFileSync(require('path').join(d.project, 'supervisor-update.log'), 'utf8');
  return d;
};
const helper = (d) => runScript('self-update.sh', ['--helper'], d.env);
const ups = (d) => d.calls().filter((c) => c.startsWith('compose up ')).length;

t.test('self-update.sh decide: acts on a digest pin only, and only while the running supervisor is not on it', () => {
  for (const pin of ['SUPERVISOR_VERSION=0.0.2\n', 'SUPERVISOR_VERSION=latest\n', '']) {
    const d = suDeploy({}, pin);
    try {
      const r = runScript('self-update.sh', [], d.env);
      a.equal(r.code, 0, r.all);
      a.deepEqual(d.calls(), [], `${JSON.stringify(pin)} is never acted on`);
    } finally { cleanDeploy(d); }
  }
  // Converged by the image compose resolves the pin to, as the container records it: no RepoDigests asked (a loaded
  // image has none). A left "running" record goes; a failed one stays.
  for (const state of ['running', 'failed']) {
    const d = suDeploy({ STUB_SUP_IMAGE: SU_NEW });
    try {
      require('fs').writeFileSync(require('path').join(d.backups, 'supervisor-update.json'), JSON.stringify({ state }));
      const r = runScript('self-update.sh', [], d.env);
      a.equal(r.code, 0, r.all);
      a.ok(!d.calls().some((c) => /^(run|image inspect|rm) /.test(c)), d.calls().join('\n'));
      a.equal(d.record() && d.record().state, state === 'running' ? undefined : 'failed');
    } finally { cleanDeploy(d); }
  }
});

t.test('self-update.sh decide: starts the helper on the running image, with the host paths; a left helper is removed, a running one left', () => {
  const run = 'run -d --rm --name mdmesh-supervisor-update --network none -v /var/run/docker.sock:/var/run/docker.sock '
    + '-v /srv/mdmesh:/srv/mdmesh -w /srv/mdmesh -v mdmesh_backups:/backups -e COMPOSE_PROJECT_NAME -e COMPOSE_FILE '
    + '-e COMPOSE_PROFILES -e COMPOSE_PROJECT_DIR=/srv/mdmesh sha256:sup-image bash /app/self-update.sh --helper';
  for (const [helperState, rm, started] of [[undefined, false, true], ['exited', true, true], ['running', false, false]]) {
    const d = suDeploy(helperState ? { STUB_HELPER: helperState } : {});
    try {
      const r = runScript('self-update.sh', [], d.env);
      a.equal(r.code, 0, r.all);
      a.equal(d.calls().includes('rm mdmesh-supervisor-update'), rm, d.calls().join('\n'));
      a.deepEqual(d.calls().filter((c) => c.startsWith('run ')), started ? [run] : [], d.calls().join('\n'));
      // Recorded before the helper starts (the status says "running" from then on); the helper's own record stays.
      if (started) a.deepEqual([d.record().state, d.record().from, d.record().to], ['running', '0.0.1', '0.0.2']);
      else { a.match(r.out, /mdmesh-supervisor-update is already running/); a.equal(d.record(), null); }
    } finally { cleanDeploy(d); }
  }
  // A helper that can't be started: a failed record, never a "running" one nothing will end.
  const d = suDeploy({ STUB_FAIL_RE: '^run -d ' });
  try {
    a.equal(runScript('self-update.sh', [], d.env).code, 1);
    a.deepEqual([d.record().state, d.record().error], ['failed', 'the helper mdmesh-supervisor-update could not be started']);
  } finally { cleanDeploy(d); }
});

t.test('self-update.sh helper: pulls, recreates with --wait, checks the new one stays up, and leaves no record', () => {
  const d = suDeploy();
  try {
    const r = helper(d);
    a.equal(r.code, 0, d.helperLog());
    const calls = d.calls(), pull = calls.indexOf('compose pull --quiet supervisor');
    const up = calls.indexOf('compose up -d --no-deps --pull never --wait --wait-timeout 90 supervisor');
    a.ok(pull >= 0 && up > pull, calls.join('\n'));
    a.equal(d.record(), null);
    a.match(d.helperLog(), /the supervisor runs 0\.0\.2/);
  } finally { cleanDeploy(d); }
});

t.test('self-update.sh helper: pulls without the update lock, waits for it while it is held, and gives up at the bound', () => {
  // The old one stopped: whoever holds the lock is moving it, so giving up puts nothing back.
  const d = suDeploy({ SU_LOCK_WAIT: '2', STUB_OLD_RUNNING: 'false' });
  try {
    const before = d.envFile(), t0 = Date.now();
    const r = runLocked(d, 'self-update.sh', ['--helper']);
    a.equal(r.status, 1, d.helperLog());
    a.ok(Date.now() - t0 >= 2000, 'it waited');
    a.ok(d.calls().includes('compose pull --quiet supervisor'), 'the pull ran while another updater held the lock');
    a.equal(ups(d), 0);
    a.equal(d.envFile(), before);
    a.equal(d.record().state, 'failed');
    a.match(d.record().error, /^the update lock could not be taken to update the supervisor to 0\.0\.2$/);
  } finally { cleanDeploy(d); }
});

t.test('self-update.sh helper: carries on once the lock is free, and decides again inside it', async () => {
  const fs = require('fs'), path = require('path');
  // holder: takes the lock, optionally moves the pin to what runs once the helper has pulled (a ./setup.sh that
  // converged while the helper waited), and frees it 2 s later.
  const held = async (d, cmd) => {
    const ready = path.join(d.dir, 'held');
    const h = cp.spawn('bash', ['-c', `exec 8<>"$1/.update.lock" && flock 8 && : > "$2" && ${cmd} sleep 2`, '_', d.project, ready, d.log]);
    await waitFor(() => fs.existsSync(ready), 'the holder');
    return h;
  };
  for (const converge of [false, true]) {
    const d = suDeploy({ SU_LOCK_WAIT: '20' });
    try {
      const h = await held(d, converge
        ? `for _ in $(seq 100); do grep -q '^compose pull ' "$3" && break; sleep 0.1; done; sed -i 's/@sha256:new/@sha256:old/; s/0.0.2/0.0.1/' "$1/.env";`
        : '');
      const r = await new Promise((res) => cp.execFile('bash', [path.join(__dirname, 'self-update.sh'), '--helper'], { env: d.env },
        (err) => res(err ? err.code : 0)));
      await new Promise((res) => (h.exitCode === null ? h.once('exit', res) : res()));
      a.equal(r, 0, d.helperLog());
      a.equal(ups(d), converge ? 0 : 1, d.calls().join('\n'));
      a.equal(d.record(), null);
    } finally { cleanDeploy(d); }
  }
});

t.test('self-update.sh helper failures: the old one still runs, or docker cannot say, or no lock held yet → recorded, nothing changed; stopped or gone → the old pin is put back', () => {
  const cases = [
    // [env, ups, .env pin after, error]
    [{ STUB_FAIL_RE: '^compose pull ' }, 0, '0.0.2@sha256:new', /^the supervisor 0\.0\.2 could not be pulled$/],
    // Before the lock, the old one stopped or gone is another updater's doing (./setup.sh): nothing is put back.
    [{ STUB_FAIL_RE: '^compose pull ', STUB_OLD_RUNNING: 'gone' }, 0, '0.0.2@sha256:new', /^the supervisor 0\.0\.2 could not be pulled$/],
    [{ STUB_FAIL_RE: '^compose up ' }, 1, '0.0.2@sha256:new', /^the supervisor 0\.0\.2 did not start$/],
    [{ STUB_NEW_STATE: 'running healthy 1', STUB_OLD_RUNNING: 'gone' }, 2, '0.0.1@sha256:old', /^the supervisor 0\.0\.2 did not stay up; 0\.0\.1 was put back$/],
    [{ STUB_NEW_STATE: 'running unhealthy 0', STUB_OLD_RUNNING: 'false' }, 2, '0.0.1@sha256:old', /did not stay up; 0\.0\.1 was put back$/],
    [{ STUB_NEW_STATE: 'running healthy 1', STUB_OLD_RUNNING: 'down' }, 1, '0.0.2@sha256:new',
      /^the supervisor 0\.0\.2 did not stay up; the previous supervisor's state could not be read, so nothing was put back$/],
    [{ STUB_FAIL_RE: '^compose up ', STUB_OLD_RUNNING: 'gone' }, 2, '0.0.1@sha256:old',
      /^the supervisor 0\.0\.2 did not start, and the previous supervisor could not be started$/],
  ];
  for (const [env, n, pin, error] of cases) {
    const d = suDeploy(env);
    try {
      const r = helper(d);
      a.equal(r.code, 1, d.helperLog());
      a.equal(ups(d), n, `${JSON.stringify(env)}:\n${d.calls().join('\n')}`);
      a.equal(d.envFile(), `SUPERVISOR_VERSION=${pin}\n`);
      a.deepEqual([d.record().state, d.record().from, d.record().to], ['failed', '0.0.1', '0.0.2']);
      a.match(d.record().error, error);
    } finally { cleanDeploy(d); }
  }
});

t.test('self-update.sh helper: never opens its log through a link, stops when it cannot open it, and its record stays JSON', () => {
  const fs = require('fs'), path = require('path');
  // A symlink, and a hard link, to another file; a directory (the open fails, even as root).
  for (const plant of ['symlink', 'hardlink', 'dir']) {
    const d = suDeploy();
    try {
      const log = path.join(d.project, 'supervisor-update.log'), other = path.join(d.dir, 'other');
      fs.writeFileSync(other, 'keep\n');
      if (plant === 'symlink') fs.symlinkSync(other, log);
      else if (plant === 'hardlink') fs.linkSync(other, log);
      else fs.mkdirSync(log);
      const r = helper(d);
      a.equal(r.code, 1, `${plant}: ${r.all}`);
      a.equal(fs.readFileSync(other, 'utf8'), 'keep\n', plant);
      a.ok(!d.calls().some((c) => c.startsWith('compose pull ')), `${plant}: ${d.calls().join('\n')}`);
      a.match(d.record().error, plant === 'dir' ? /could not be written$/ : /is a link, not a file; remove it$/);
    } finally { cleanDeploy(d); }
  }
  // A quote and a backslash in a hand-set version still give a record the status can read.
  const d = suDeploy({ STUB_FAIL_RE: '^compose pull ' }, 'SUPERVISOR_VERSION=0.0"2\\x@sha256:new\n');
  try {
    a.equal(helper(d).code, 1, d.helperLog());
    a.equal(d.record() && d.record().to, '0.0"2\\x');
    a.match(d.record().error, /^the supervisor 0\.0"2\\x could not be pulled$/);
  } finally { cleanDeploy(d); }
});

t.test('server.js: every poll runs self-update.sh (no GitHub needed), never with APPLY_SUPPORTED=0; the status carries its record',
  { timeout: 30000 }, async (tt) => {
    const fs = require('fs'), path = require('path');
    let sup = null, d = null;
    tt.after(async () => { await stopChild(sup && sup.child); if (d) cleanDeploy(d); });
    const status = async () => sup.status();
    for (const applySupported of ['1', '0']) {
      d = suDeploy({ STUB_WAIT: '2' }); // the helper exits 2 s after it starts, without writing how it ended
      fs.writeFileSync(path.join(d.dir, 'supervisor-update.json'), JSON.stringify({ state: 'failed', from: '0.0.1', to: '0.0.2', at: 1, error: 'x' }));
      // BACKUP_DIR: where self-update.sh records, beside AUTO_FILE as in the image (both /backups).
      sup = await spawnSupervisor(d.dir, { ...d.env, APPLY_SUPPORTED: applySupported, COMPOSE_PROJECT_DIR: d.project, BACKUP_DIR: d.dir }, /supervisor on/);
      if (applySupported === '1') {
        await waitFor(() => d.calls().some((c) => c.startsWith('run -d --rm --name mdmesh-supervisor-update ')), 'the helper start');
        await waitFor(() => /\[self-update\] updating the supervisor from 0\.0\.1 to 0\.0\.2/.test(sup.log()), 'its log line');
        const { state, from, to } = (await status()).supervisorUpdate;
        a.deepEqual([state, from, to], ['running', '0.0.1', '0.0.2'], 'the new record replaced the failed one');
        await waitFor(async () => (await status()).supervisorUpdate.state === 'failed', 'the record of a helper gone without one', 10000);
        a.match((await status()).supervisorUpdate.error, /stopped before it finished/);
      } else {
        a.deepEqual((await status()).supervisorUpdate, { state: 'failed', from: '0.0.1', to: '0.0.2', at: 1, error: 'x' });
        await waitFor(async () => (await status()).checkedAt, 'the poll');
        await new Promise((r) => setTimeout(r, 1000));
        a.deepEqual(d.calls(), [], 'nothing ran');
      }
      fs.rmSync(path.join(d.dir, 'supervisor-update.json'));
      a.ok('supervisorUpdate' in (await status()));
      a.equal((await status()).supervisorUpdate, null);
      await stopChild(sup.child); cleanDeploy(d); sup = null; d = null;
    }
  });

t.test('server.js: a running record left by a self-update.sh or helper that is gone is recorded failed at start; kept while docker cannot say',
  { timeout: 30000 }, async (tt) => {
    const fs = require('fs'), path = require('path');
    let sup = null, d = null;
    tt.after(async () => { await stopChild(sup && sup.child); if (d) cleanDeploy(d); });
    const own = { state: 'failed', from: '0.0.1', to: '0.0.2', at: 2, error: 'the supervisor 0.0.2 could not be pulled' };
    for (const wait of ['', 'down', '2']) {
      // No supervisor container to read: self-update.sh exits at once, leaving the record from before the start.
      d = suDeploy({ STUB_SUP_IDS: '', STUB_WAIT: wait });
      fs.writeFileSync(path.join(d.dir, 'supervisor-update.json'), JSON.stringify({ state: 'running', from: '0.0.1', to: '0.0.2', at: 1 }));
      sup = await spawnSupervisor(d.dir, { ...d.env, APPLY_SUPPORTED: '1', COMPOSE_PROJECT_DIR: d.project, BACKUP_DIR: d.dir }, /supervisor on/);
      await waitFor(() => d.calls().includes('wait mdmesh-supervisor-update'), 'docker wait on the helper');
      // A helper that writes how it ended while it is waited on (2 s): its own message is kept, not the generic one.
      if (wait === '2') fs.writeFileSync(path.join(d.dir, 'supervisor-update.json'), JSON.stringify(own));
      await new Promise((r) => setTimeout(r, wait === '2' ? 3000 : 500));
      const { state, from, to, error } = (await sup.status()).supervisorUpdate;
      if (wait === '2') a.deepEqual([state, from, to, error], ['failed', '0.0.1', '0.0.2', own.error], "the helper's own message is kept");
      else if (wait === 'down') a.deepEqual([state, from, to], ['running', '0.0.1', '0.0.2'], 'left while docker cannot say');
      else a.deepEqual([state, from, to, /stopped before it finished/.test(error)], ['failed', '0.0.1', '0.0.2', true]);
      await stopChild(sup.child); cleanDeploy(d); sup = null; d = null;
    }
  });
