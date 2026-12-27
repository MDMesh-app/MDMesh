// Update status from the decoupled supervisor. NOT under /rest — it's served at the origin by Caddy
// (handle /update/* → supervisor), independent of the Java server.
import { REQUEST_TIMEOUT_MS, SLOW_REQUEST_TIMEOUT_MS } from './client';

/** Live state of an in-progress (or last) apply. Phases: authorizing→backup→pull→recreate→
 *  healthcheck→done; failures end at rollback→rolled_back or failed. A Roll back (trigger 'rollback', pressed on
 *  /recovery) runs rollback→rolled_back when it worked, or failed; its toVersion is null until it ends, then the
 *  version the server runs. Read it through applyOutcome (data/updateStatus). */
export interface ApplyState {
  phase: string;
  fromVersion: string;
  toVersion: string | null;
  trigger: 'manual' | 'auto' | 'rollback';
  startedAt: number;
  finishedAt: number | null;
  error: string | null;
}

export interface UpdateStatus {
  current: string;
  latest: string | null;
  updateAvailable: boolean;
  /** Why the newer verified release (`latest`) can't be installed by this updater, which then doesn't offer it, in
   *  the supervisor's words; `blockedCode` names the cause. Absent from a supervisor before 0.6.0. */
  blocked?: string | null;
  blockedCode?: 'platform' | 'owner' | 'digests' | null;
  /** This updater serves /files/agent.apk (Docker installs); false where a published copy is served (native).
   *  Absent from a supervisor before 0.6.0. */
  apkServed?: boolean;
  /** The platform this updater pulls images for (linux/amd64, linux/arm64). Absent from a supervisor before 0.6.0. */
  platform?: string;
  verified: boolean;
  channel: string | null;
  checkedAt: number | null;
  error: string | null;
  apply: ApplyState | null;
  /** The last Update or Roll back the updater refused, and why: nothing was started or changed, and `apply` stays the
   *  record before it. Cleared when the next one starts. Absent before 0.6.3. */
  refused?: { reason: string; trigger: 'manual' | 'auto' | 'rollback'; at: number } | null;
  /** What Roll back would restore: the version it goes back to, from which, and when its backup was taken (ms); null
   *  when it would be refused (no backup left for it). Absent before 0.6.3. */
  rollback?: { to: string; from: string; takenAt: number } | null;
  auto: boolean;
  /** The release automatic updates will not apply again (its update failed or was rolled back), from the
   *  supervisor's auto.json `skipVersion`. A manual Update still applies it; a newer release still auto-applies. */
  autoSkipped?: string | null;
  /** False on deployments that can't self-apply (native installs) — hide apply/auto controls.
   *  Absent (older supervisor) means supported. */
  applySupported?: boolean;
  /** The agent APK the updater offers for enrollment and rollouts (see `of`), or null. */
  apk: {
    version: string;
    versionCode: number;
    sha256: string;
    available: boolean;
    /** Whose agent: the running release's, or the latest release's when the running version is unknown (a
     *  development build). An agent is never offered ahead of a server whose release is known (0.6.0+). */
    of?: 'latest' | 'running';
  } | null;
  /** The security releases the offered update skips over (newer than `current`, older than `latest`; `latest` too
   *  when it is `blocked`), oldest first, from the verified manifest's securityReleases. Empty when nothing is skipped or the manifest isn't verified;
   *  absent from a supervisor before 0.5.0. */
  missedSecurity?: string[];
  /** The updater updating itself to the release an update pinned: running, or the last attempt that failed (its error
   *  says what it did then); pending while it decides whether to, right after an update or Roll back; null when there
   *  is nothing to report. Absent from an updater before 0.7.0, which updates never move (docs/UPGRADING.md, Updating
   *  from 0.6.x). */
  supervisorUpdate?:
    | { state: 'pending' }
    | { state: 'running' | 'failed'; from: string; to: string; at: number; error?: string }
    | null;
  /** Release notes / link / date for the picked release, or null when there's no release. */
  release: { notes: string | null; url: string | null; publishedAt: string | null } | null;
}

/** What /update/status answers a caller with neither a session nor the recovery token (0.7.0 on; older ones answer
 *  everyone in full): the running version and the last run's progress, while it runs and for 15 minutes after it
 *  ends, without its error. A Docker update recreates the server, so an open console gets this until it signs in again. */
export interface PublicStatus {
  view: 'public';
  applySupported?: boolean;
  current: string;
  apply: Omit<ApplyState, 'error'> | null;
}

export const isPublic = (s: UpdateStatus | PublicStatus | null): s is PublicStatus => !!s && 'view' in s && s.view === 'public';

/** Phases that mean an apply has settled and the UI should stop spinning. */
export const APPLY_TERMINAL = ['done', 'rolled_back', 'failed'];
export const isApplyTerminal = (p?: string | null): boolean => !!p && APPLY_TERMINAL.includes(p);

export async function getUpdateStatus(): Promise<UpdateStatus | PublicStatus | null> {
  try {
    const r = await fetch('/update/status', {
      headers: { Accept: 'application/json' },
      signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
    });
    if (!r.ok) return null;
    return (await r.json()) as UpdateStatus | PublicStatus;
  } catch {
    return null; // supervisor not reachable (e.g. dev without the stack) → no banner
  }
}

/** Force an on-demand poll of GitHub and return the refreshed status (authz'd + rate-limited server-side). */
export async function checkForUpdates(): Promise<UpdateStatus | null> {
  try {
    const r = await fetch('/update/check', {
      method: 'POST',
      credentials: 'include',
      headers: { Accept: 'application/json', 'X-MDMesh-Console': '1' },
      // The updater asks GitHub before it answers.
      signal: AbortSignal.timeout(SLOW_REQUEST_TIMEOUT_MS),
    });
    return r.ok ? ((await r.json()) as UpdateStatus) : null;
  } catch {
    return null;
  }
}

/**
 * The updater's own reason for a refusal, if it gave one. Without one (or with no answer at all) the caller says its
 * plain sentence, never an HTTP status or a browser error.
 */
async function updaterReason(r: Response): Promise<string | undefined> {
  const body: unknown = await r.json().catch(() => null);
  const error = (body as { error?: unknown } | null)?.error;
  return typeof error === 'string' && error ? error : undefined;
}

/** Kick off a one-click apply. credentials:'include' forwards JSESSIONID for the supervisor's authz. */
export async function applyUpdate(): Promise<{ ok: boolean; error?: string }> {
  try {
    const r = await fetch('/update/apply', {
      method: 'POST',
      credentials: 'include',
      headers: { Accept: 'application/json', 'X-MDMesh-Console': '1' },
      // A start that is only slow must not read as refused.
      signal: AbortSignal.timeout(SLOW_REQUEST_TIMEOUT_MS),
    });
    if (r.status === 202) return { ok: true };
    return { ok: false, error: await updaterReason(r) };
  } catch {
    return { ok: false };
  }
}

/** Toggle unattended ("automatic") updates. */
export async function setAutoUpdate(auto: boolean): Promise<{ ok: boolean; error?: string }> {
  try {
    const r = await fetch('/update/auto', {
      method: 'POST', credentials: 'include',
      headers: { 'content-type': 'application/json', Accept: 'application/json', 'X-MDMesh-Console': '1' },
      body: JSON.stringify({ auto }),
      signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
    });
    if (r.ok) return { ok: true };
    return { ok: false, error: await updaterReason(r) };
  } catch {
    return { ok: false };
  }
}
