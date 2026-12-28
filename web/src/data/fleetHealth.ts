// Fleet health rules shared by the Overview, the Devices list and the device page (the v0.3 console's DashboardPage rules):
// a device is offline by recency of its last check-in; an online device whose configuration needs an admin's look
// is "attention"; a device the server delivered a factory reset to is "wiped", whatever its last check-in says.
// Pure functions, no React.
import { DEVICE_RESET_LABEL, SOME_DEFERRED_LABEL, type ConfigSyncState, type ConfigSyncSummary } from '../api/configSync';
import type { DeviceView } from '../api/devices';
import { isOnline } from './presence';

/** A configuration verdict (summarizeStatus output). */
export interface SyncVerdict {
  tone: 'ok' | 'warn' | 'alert' | 'idle';
  label: string;
  state?: ConfigSyncState;
}

export type Presence = 'online' | 'attention' | 'offline' | 'wiped';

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
 * Wiped first (DeviceView.wipedAt: it erased itself, so its last check-in says nothing), then offline (recency of the
 * last check-in); a still-reporting device with a configuration issue is attention.
 */
export function presenceOf(lastUpdate: number | undefined, hasIssue: boolean, now?: number, wipedAt?: number): Presence {
  if (wipedAt != null) return 'wiped';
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
  const c: FleetCounts = { online: 0, attention: 0, offline: 0, wiped: 0, unchecked: 0 };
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
    if (d.configurationId == null || d.wipedAt != null || !isOnline(d.lastUpdate, now)) return false;
    const s = byConfig.get(d.configurationId);
    return !s || !isCleanSummary(s);
  });
}
