// README images show the newest release everywhere (the newest vX.Y.Z git tag), so a reader sees what they get.
// In the console shots the server runs it and is up to date, as the supervisor reports it (current == latest, no
// update on offer); agents run it too, rolling out to the canaries, except one older agent (LOBBY-PAD), which the
// sample sync data marks as too old for configuration sync. Build numbers are release/version.sh's.
// The shared screenshot fixtures (scripts/shots) keep their own versions for the parity tests.
// Applied in place to the harness's shared `fx` and `appsFx` before any page is opened (its REST answers read them
// per request).
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const run = (cmd, args) => execFileSync(cmd, args, { cwd: ROOT, encoding: 'utf8' }).trim();
const versionCode = (v) => Number(run(path.join(ROOT, 'release/version.sh'), [v]));

// Release tags only (vX.Y.Z, as release.yml requires), newest first.
const tags = run('git', ['tag', '--list', 'v*', '--sort=-v:refname']).split('\n').filter((t) => /^v\d+\.\d+\.\d+$/.test(t));
if (!tags.length) throw new Error('versions.mjs needs a vX.Y.Z release tag; fetch them (git fetch --tags)');
export const NEWEST = tags[0].slice(1);
export const AGENT = { version: NEWEST, build: versionCode(NEWEST) };
const OLD_AGENT = '0.2.6';

export function applyReadmeVersions(fx, appsFx) {
  const u = fx.updateStatus;
  Object.assign(u, { current: NEWEST, latest: NEWEST, updateAvailable: false });
  u.apk = { ...u.apk, version: AGENT.version, versionCode: AGENT.build, of: 'running' };
  if (u.release) {
    u.release = {
      ...u.release,
      notes: u.release.notes.replace(/^v\S+/, `v${NEWEST}`),
      url: u.release.url.replace(/v[\d.]+$/, `v${NEWEST}`),
    };
  }
  const r = fx.activeRollout;
  r.targetVersion = AGENT.version;
  r.apkVersionCode = AGENT.build;
  if (r.progress) r.progress.targetVersion = AGENT.version;
  for (const d of fx.devices) d.launcherVersion = d.number === 'LOBBY-PAD' ? OLD_AGENT : AGENT.version;
  fx.state.agentVersion = AGENT.version;
  // The Apps page's own library (harness appsFx), with one version per app.
  for (const a of [...fx.applications, ...appsFx.applications, ...Object.values(appsFx.versions).flat()]) {
    if (a.pkg === 'com.lunacy.mdm.agent' || a.applicationId === 1) Object.assign(a, { pkg: 'com.mdmesh.agent', version: AGENT.version, versionCode: AGENT.build });
  }
}

/** Version strings that must not appear on a README shot (the shared fixtures' own versions). */
export const STALE = /\b0\.1\.1[0-9]\b/;
