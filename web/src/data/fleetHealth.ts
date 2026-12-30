// Fleet health rules shared by the Overview, the Devices list and the device page (the v0.3 console's DashboardPage rules):
// a device is offline by recency of its last check-in; a device in its configured quiet window (or opening grace) that
// was healthy up to close is "outsideSchedule"; an online device whose configuration needs an admin's look is
// "attention"; a device the server delivered a factory reset to is "wiped", whatever its last check-in says.
// Pure functions, no React.
import type { IntlShape } from 'react-intl';
import { EPHEMERAL_COMMAND_TTL_MS, isEphemeralCommandType } from '../api/commands';
import { DEVICE_RESET_LABEL, SOME_DEFERRED_LABEL, type ConfigSyncState, type ConfigSyncSummary } from '../api/configSync';
import type { DeviceView } from '../api/devices';
import { ONLINE_WINDOW_MS, isOnline } from './presence';

/** A configuration verdict (summarizeStatus output). */
export interface SyncVerdict {
  tone: 'ok' | 'warn' | 'alert' | 'idle';
  label: string;
  state?: ConfigSyncState;
}

export type Presence = 'online' | 'attention' | 'outsideSchedule' | 'offline' | 'wiped';

/** Server-computed quiet window bounds (epoch ms, nullable when no schedule is active or device is inside active hours). */
export interface QuietWindow {
  quietFrom?: number | null;
  quietUntil?: number | null;
}

function validQuietBounds(quiet: QuietWindow | null | undefined): { from: number; until: number } | null {
  if (!quiet) return null;
  const { quietFrom, quietUntil } = quiet;
  if (typeof quietFrom !== 'number' || !Number.isFinite(quietFrom)) return null;
  if (typeof quietUntil !== 'number' || !Number.isFinite(quietUntil)) return null;
  if (quietUntil <= quietFrom) return null;
  return { from: quietFrom, until: quietUntil };
}

/**
 * True right now during the server-computed quiet window (`quietFrom <= now < quietUntil`), even if the device
 * checked in a few minutes earlier. Drives destructive-action and delivery-delay warnings immediately at closing.
 */
export function isCurrentlyQuiet(device: QuietWindow | null | undefined, now: number = Date.now()): boolean {
  const b = validQuietBounds(device);
  return b !== null && now >= b.from && now < b.until;
}

/**
 * True during the opening grace window (`quietUntil <= now < quietUntil + ONLINE_WINDOW_MS`) for a device that was
 * healthy up to close (`lastUpdate >= quietFrom - ONLINE_WINDOW_MS`) and has not yet checked in since opening.
 * UI surfaces show "Waiting for check-in" during this window and never name a past opening time.
 */
export function isInOpeningGrace(
  lastUpdate: number | undefined,
  quiet: QuietWindow | null | undefined,
  now: number = Date.now(),
): boolean {
  const b = validQuietBounds(quiet);
  if (!b || lastUpdate == null) return false;
  if (lastUpdate < b.from - ONLINE_WINDOW_MS) return false;
  return now >= b.until && now < b.until + ONLINE_WINDOW_MS && lastUpdate < b.until;
}

/**
 * True when a device should be classified as `outsideSchedule`:
 * - Dead-before-close guard: must have been seen within 30 min of closing (`lastUpdate >= quietFrom - ONLINE_WINDOW_MS`),
 *   or during the quiet window. A device that died at noon on a 15:45 close stays `offline` overnight.
 * - During quiet hours (`quietFrom <= now < quietUntil`) -> `outsideSchedule` (even if seen 5 min ago).
 * - During opening grace (`quietUntil <= now < quietUntil + ONLINE_WINDOW_MS`) when not yet seen since opening ->
 *   `outsideSchedule` (ages out to `offline` at `quietUntil + 30 min`).
 */
export function isOutsideSchedule(
  lastUpdate: number | undefined,
  quiet: QuietWindow | null | undefined,
  now: number = Date.now(),
): boolean {
  const b = validQuietBounds(quiet);
  if (!b || lastUpdate == null) return false;
  if (lastUpdate < b.from - ONLINE_WINDOW_MS) return false;
  if (now >= b.from && now < b.until) return true;
  return now >= b.until && now < b.until + ONLINE_WINDOW_MS && lastUpdate < b.until;
}

/**
 * Merges a polled DeviceState snapshot over an initial DeviceView row. Once DeviceState has loaded (non-null),
 * its explicit quietFrom/quietUntil values — including explicit null/absent clears when a window opens or a schedule
 * is removed — replace stale bounds from the initial list row.
 */
export function effectiveQuietWindow(
  device: QuietWindow | null | undefined,
  state: QuietWindow | null | undefined,
  stateLoaded: boolean,
): QuietWindow | undefined {
  if (stateLoaded && state != null) {
    return {
      quietFrom: typeof state.quietFrom === 'number' && Number.isFinite(state.quietFrom) ? state.quietFrom : undefined,
      quietUntil: typeof state.quietUntil === 'number' && Number.isFinite(state.quietUntil) ? state.quietUntil : undefined,
    };
  }
  return device ?? undefined;
}

export type ScheduleDelayInfo =
  | { kind: 'quiet'; quietUntil: number; expiresBeforeOpening: boolean }
  | { kind: 'openingGrace' };

/** Monotonic severity rank for schedule warnings so open dialogs can detect worsening across a boundary. */
export function scheduleDelaySeverity(delay: ScheduleDelayInfo | null): number {
  if (!delay) return 0;
  if (delay.kind === 'openingGrace') return 1;
  return delay.expiresBeforeOpening ? 3 : 2;
}

const MAX_BOUNDARY_WAIT_MS = 24 * 60 * 60 * 1000;

/**
 * Returns the earliest upcoming quiet-schedule transition timestamp (`quietFrom`, `quietUntil`, end of opening
 * grace `quietUntil + ONLINE_WINDOW_MS`, and for 60-minute ephemeral commands the expiry-threshold crossing
 * `quietUntil - EPHEMERAL_COMMAND_TTL_MS`) strictly after `now` and within 24 hours, or `null` if none applies.
 */
export function nextScheduleBoundaryMs(
  items: QuietWindow | null | undefined | ReadonlyArray<QuietWindow | null | undefined>,
  now: number = Date.now(),
  commandType?: string,
): number | null {
  const list = Array.isArray(items) ? items : [items];
  const cutoff = now + MAX_BOUNDARY_WAIT_MS;
  const ephemeral = Boolean(commandType && isEphemeralCommandType(commandType));
  let soonest: number | null = null;
  for (const item of list) {
    const b = validQuietBounds(item);
    if (!b) continue;
    const candidates = [b.from, b.until, b.until + ONLINE_WINDOW_MS];
    if (ephemeral) {
      const ttlBoundary = b.until - EPHEMERAL_COMMAND_TTL_MS;
      if (ttlBoundary > b.from) candidates.push(ttlBoundary);
    }
    for (const ts of candidates) {
      if (ts > now && ts <= cutoff && (soonest === null || ts < soonest)) {
        soonest = ts;
      }
    }
  }
  return soonest;
}

/**
 * Computes delivery-delay warning info for a device and optional command type:
 * - Quiet hours (`quietFrom <= now < quietUntil`): names the upcoming opening time and flags 60-minute ephemeral
 *   commands (`device.reboot`, `device.ring`, `device.ringStop`, `device.alert`) that will expire before opening.
 * - Opening grace: signals "Waiting for check-in" without ever naming a past opening time.
 */
export function scheduleDelayFor(
  device: (QuietWindow & { lastUpdate?: number }) | null | undefined,
  commandType?: string,
  now: number = Date.now(),
): ScheduleDelayInfo | null {
  if (!device) return null;
  if (isCurrentlyQuiet(device, now)) {
    const quietUntil = device.quietUntil as number;
    const expiresBeforeOpening =
      Boolean(commandType && isEphemeralCommandType(commandType)) && now + EPHEMERAL_COMMAND_TTL_MS < quietUntil;
    return { kind: 'quiet', quietUntil, expiresBeforeOpening };
  }
  if (isInOpeningGrace(device.lastUpdate, device, now)) {
    return { kind: 'openingGrace' };
  }
  return null;
}

/** Formats an upcoming quiet-window opening timestamp in the operator's local time zone. */
export function formatQuietOpeningTime(intl: IntlShape, quietUntil: number, now: number = Date.now()): string {
  const openDate = new Date(quietUntil);
  const nowDate = new Date(now);
  const sameDay =
    openDate.getFullYear() === nowDate.getFullYear() &&
    openDate.getMonth() === nowDate.getMonth() &&
    openDate.getDate() === nowDate.getDate();
  if (sameDay) {
    return intl.formatTime(openDate, { hour: 'numeric', minute: '2-digit' });
  }
  return intl.formatDate(openDate, { weekday: 'short', hour: 'numeric', minute: '2-digit' });
}

/**
 * How complete the configuration check is. 'pending': the first answers are still on their way, so which online devices
 * are healthy isn't known. 'failed': it couldn't be asked. 'partial': some online devices stay unknown (the probe was
 * capped, some probes failed) or are being asked again: what is counted is a lower bound.
 */
export type SyncCheck = 'pending' | 'failed' | 'partial' | 'complete';

/** Online devices whose configuration state is probed per device (one request each). */
export const ATTENTION_PROBE_CAP = 50;

/** Kinds of configuration problem worth an admin's look; "Applying" and "Not reported yet" are transient. */
export type IssueKind = 'failed' | 'outOfSync' | 'agentTooOld' | 'deferred' | 'reset';

export const ISSUE_ORDER: ReadonlyArray<IssueKind> = ['failed', 'outOfSync', 'agentTooOld', 'deferred', 'reset'];

export function issueKind(v: SyncVerdict | null | undefined): IssueKind | null {
  if (!v) return null;
  if (v.state) {
    switch (v.state) {
      case 'apply_failed':
        return 'failed';
      case 'out_of_sync':
      case 'app_permissions_unsupported':
      case 'sections_unsupported':
        return 'outOfSync';
      case 'unsupported':
        return 'agentTooOld';
      case 'in_sync_deferred':
        return 'deferred';
      case 'device_reset':
        return 'reset';
      default:
        return null;
    }
  }
  if (v.tone === 'alert') return 'failed';
  if (v.label === 'Out of sync') return 'outOfSync';
  if (v.label === 'Agent too old') return 'agentTooOld';
  if (v.label === SOME_DEFERRED_LABEL) return 'deferred';
  if (v.label === DEVICE_RESET_LABEL) return 'reset';
  return null;
}

export function isConfigIssue(v: SyncVerdict | null | undefined): boolean {
  return issueKind(v) !== null;
}

/** Why a device needs attention, in the same words on every page. */
export const ISSUE_REASON: Record<IssueKind, string> = {
  failed: 'Configuration failed to apply',
  outOfSync: 'Configuration out of sync',
  agentTooOld: 'Agent too old for configuration sync',
  deferred: 'Some settings deferred',
  reset: 'Configuration out of date on the device',
};

export const ISSUE_TONE: Record<IssueKind, 'alert' | 'warn'> = {
  failed: 'alert',
  outOfSync: 'warn',
  agentTooOld: 'warn',
  deferred: 'warn',
  reset: 'warn',
};

/**
 * Wiped first (DeviceView.wipedAt: it erased itself, so its last check-in says nothing), then outsideSchedule (in a
 * configured quiet window or opening grace after being healthy up to close), then offline (recency of the last
 * check-in); a still-reporting device with a configuration issue is attention.
 */
export function presenceOf(
  lastUpdate: number | undefined,
  hasIssue: boolean,
  now?: number,
  wipedAt?: number,
  quiet?: QuietWindow | null,
): Presence {
  if (wipedAt != null) return 'wiped';
  if (isOutsideSchedule(lastUpdate, quiet, now)) return 'outsideSchedule';
  if (!isOnline(lastUpdate, now)) return 'offline';
  return hasIssue ? 'attention' : 'online';
}

/** Devices by presence, with the online ones whose configuration state isn't known kept apart from the healthy ones. */
export interface FleetCounts extends Record<Presence, number> {
  unchecked: number;
}

export function countFleet(
  devices: ReadonlyArray<DeviceView>,
  presence: (d: DeviceView) => Presence,
  isKnown: (d: DeviceView) => boolean,
): FleetCounts {
  const c: FleetCounts = { online: 0, attention: 0, outsideSchedule: 0, offline: 0, wiped: 0, unchecked: 0 };
  for (const d of devices) {
    const p = presence(d);
    c[p === 'online' && !isKnown(d) ? 'unchecked' : p]++;
  }
  return c;
}

/**
 * A count that rests on the configuration check (healthy, or needing attention): null while it isn't known, "3+" when
 * some devices weren't checked. Never the bare number of the devices no problem was found on yet.
 */
export function checkedCount(n: number, check: SyncCheck): string | null {
  if (check === 'complete') return String(n);
  return check === 'partial' ? `${n}+` : null;
}

/**
 * A configuration whose devices are all in sync: nothing out of sync, unsupported, never seen, deferred or failed.
 * A row with only wiped devices has no live device to vouch for, so it isn't clean.
 */
export function isCleanSummary(s: ConfigSyncSummary): boolean {
  return (
    s.total > 0 &&
    s.inSync === s.total &&
    s.outOfSync === 0 &&
    s.unsupported === 0 &&
    s.neverSeen === 0 &&
    (s.deferred ?? 0) === 0 &&
    (s.failed ?? 0) === 0
  );
}

/**
 * Online devices whose configuration state has to be asked per device: those in a configuration the summary does not
 * call clean (or does not mention). Wiped ones never are: they can't be attention. The caller probes at most
 * ATTENTION_PROBE_CAP of them.
 */
export function suspectDevices(devices: ReadonlyArray<DeviceView>, summary: ReadonlyArray<ConfigSyncSummary>, now?: number): DeviceView[] {
  const byConfig = new Map(summary.map((s) => [s.configurationId, s]));
  return devices.filter((d) => {
    if (d.configurationId == null || d.wipedAt != null || isOutsideSchedule(d.lastUpdate, d, now) || !isOnline(d.lastUpdate, now)) return false;
    const s = byConfig.get(d.configurationId);
    return !s || !isCleanSummary(s);
  });
}
