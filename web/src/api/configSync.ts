import { defineMessages, type MessageDescriptor } from 'react-intl';
import { apiClient } from './client';
import type { DeviceEvent } from './events';

/** Canonical configuration sync state classified by the server ({@code ConfigSyncState.State}). */
export type ConfigSyncState =
  | 'no_configuration'
  | 'wiped'
  | 'unsupported'
  | 'in_sync'
  | 'in_sync_deferred'
  | 'applying'
  | 'apply_failed'
  | 'app_permissions_unsupported'
  | 'sections_unsupported'
  | 'device_reset'
  | 'out_of_sync'
  | 'never_seen';

export interface ConfigStatus {
  configurationId?: number | null;
  currentRevision?: string | null;
  appliedRevision?: string | null;
  appliedAt?: number | null;
  inSync: boolean;
  supported: boolean;
  /** Canonical sync state classified by the server (absent on older servers). */
  state?: ConfigSyncState;
  /**
   * The device applied all of its configuration but the app permission rules, which its agent can't apply (absent on
   * older servers). It stays out of sync, and sending the configuration again changes nothing.
   */
  appPermissionsUnsupported?: boolean;
  /** Non-empty sections withheld because the device's agent lacks their capability (absent when none). */
  unsupportedSections?: string[];
  lastCommand?: { id: number; status: string; detail?: string | null; createdAt?: number; completedAt?: number } | null;
  /**
   * The kiosk background image the device's configuration specifies (absent without one, and on older servers). Not
   * what the device shows: agents don't report that yet.
   */
  kioskBackgroundImage?: {
    url: string;
    sha256: string;
    /** As config.apply 1.10 sends them: only when not the default (fill, centre). */
    fit?: 'fit';
    focalX?: number;
    focalY?: number;
  } | null;
}

export interface ConfigSyncSummary {
  configurationId: number; total: number; inSync: number; outOfSync: number; unsupported: number; neverSeen: number;
  /** Of inSync: devices whose latest config.apply deferred some settings (absent on older servers). */
  deferred?: number;
  /** Of outOfSync: devices whose latest config.apply failed (absent on older servers). */
  failed?: number;
  /** Wiped devices still on this configuration: outside total, but they block deleting it (absent on older servers). */
  wiped?: number;
}

/** Shape of `lastCommand.detail` for config.apply (proto/payloads/config-apply-result.schema.json). */
export interface ConfigOutcomes { revision?: string; outcomes: Record<string, string> }

export function getConfigStatus(deviceId: number | string): Promise<ConfigStatus | null> {
  return apiClient.get<ConfigStatus | null>(`/private/agent/v1/devices/${deviceId}/configStatus`);
}

export function getSyncSummary(): Promise<ConfigSyncSummary[]> {
  return apiClient.get<ConfigSyncSummary[]>('/private/agent/v1/configurations/syncSummary');
}

export function parseOutcomes(detail: string | null | undefined): ConfigOutcomes | null {
  if (!detail) return null;
  try {
    const v = JSON.parse(detail) as Partial<ConfigOutcomes>;
    return v && typeof v === 'object' && v.outcomes && typeof v.outcomes === 'object' && !Array.isArray(v.outcomes)
      ? { revision: typeof v.revision === 'string' ? v.revision : undefined, outcomes: v.outcomes }
      : null;
  } catch { return null; }
}

/**
 * Applied revision an agent reports when its configuration is out of date on the device, so the server re-sends it:
 * after turning Wi-Fi back on by itself (Wi-Fi radio self-heal, 0.3.4+) or a strict Private DNS host off, recovering
 * storage, lifting Factory reset: Block for a wipe, holding a newer configuration that didn't fully apply, failing to
 * re-apply it after a restart, or holding none (its store was lost, or nothing was applied yet; 0.6.0+).
 */
export const DEVICE_RESET_REVISION = '0'.repeat(64);
export const DEVICE_RESET_LABEL = 'Out of date on the device';

/** Causes written as messages: new ones start here, and the ones below move over as the console is translated. */
const staleCauseMessages = defineMessages({
  privateDnsFallback: {
    id: 'devices.config.staleCause.privateDnsFallback',
    defaultMessage: 'The device set Private DNS to automatic after losing contact with the server.',
  },
});

/** Device events that leave the configuration out of date on the device, and what each means for it. */
const STALE_CAUSES: Readonly<Record<string, string | MessageDescriptor>> = {
  storageRecovered: 'The device restored settings its storage had damaged.',
  wipeNotStarted: 'A factory reset didn’t start, so the device went back to its settings.',
  configReapplyFailed: 'The device couldn’t fully apply its configuration again after a restart.',
  ...staleCauseMessages,
};

/**
 * How long before the device first reported the configuration out of date an event may be and still explain it. The
 * agent records the event just before a check-in (the heartbeat's is at most about 10 minutes away), and the event
 * carries the device's clock while the report time is the server's. An older one (a device offline for hours after it)
 * names no cause rather than a wrong one.
 */
export const STALE_CAUSE_WINDOW_MS = 15 * 60_000;

/**
 * Why the configuration is out of date on the device: the latest event that explains it, from around [appliedAt] (when
 * the device first reported it, ConfigStatus.appliedAt) on, and after the last config.apply that completed. That apply
 * re-applied the whole configuration, so an event before it was resolved, and the device is out of date again for
 * another reason (PR #227 review). Only a config.apply brings it back in date: the device's own re-apply leaves it
 * marked out of date. Null when none explains it: the Wi-Fi radio self-heal records no event, and an older event would
 * mislabel today's state. Events carry the device's clock, the rest the server's, so this assumes a roughly right device
 * clock: one running fast can still name an event the apply resolved.
 */
export function staleCause(
  events: ReadonlyArray<DeviceEvent> | undefined,
  status: Pick<ConfigStatus, 'appliedAt' | 'lastCommand'>,
): string | MessageDescriptor | null {
  if (status.appliedAt == null) return null;
  const since = status.appliedAt - STALE_CAUSE_WINDOW_MS;
  const applied = status.lastCommand?.status === 'done' ? status.lastCommand.completedAt : undefined;
  let latest: DeviceEvent | null = null;
  for (const e of events ?? []) {
    if (!Object.prototype.hasOwnProperty.call(STALE_CAUSES, e.type) || e.ts < since || (applied != null && e.ts <= applied)) continue;
    if (!latest || e.ts > latest.ts) latest = e;
  }
  return latest ? STALE_CAUSES[latest.type] : null;
}

/** In sync, but the agent skipped some settings on purpose (e.g. Wi-Fi radio Off while Wi-Fi is the only network). */
export const SOME_DEFERRED_LABEL = 'In sync (some settings deferred)';

/** Canonical sync state: uses the server-classified `state` when present, falling back for older servers. */
export function effectiveState(s: ConfigStatus | null): ConfigSyncState {
  if (!s || s.configurationId == null) return 'no_configuration';
  if (s.state) return s.state;
  if (!s.supported) return 'unsupported';
  const st = s.lastCommand?.status;
  if (!s.inSync && (st === 'pending' || st === 'delivered')) return 'applying';
  const parsed = parseOutcomes(s.lastCommand?.detail);
  const matchesCurrent = !parsed?.revision || !s.currentRevision || parsed.revision === s.currentRevision;
  const outcomes = matchesCurrent ? (parsed?.outcomes ?? {}) : {};
  const hasFailed = Object.values(outcomes).some((o) => typeof o === 'string' && o.startsWith('failed'));
  const hasDeferred = Object.values(outcomes).some((o) => typeof o === 'string' && o.startsWith('deferred'));
  if (matchesCurrent && (st === 'failed' || st === 'unsupported' || (st === 'done' && hasFailed))) {
    return 'apply_failed';
  }
  if (s.inSync) {
    return hasDeferred ? 'in_sync_deferred' : 'in_sync';
  }
  if (s.unsupportedSections && s.unsupportedSections.length > 0) {
    return s.unsupportedSections.length === 1 && s.unsupportedSections[0] === 'appPermissions'
      ? 'app_permissions_unsupported'
      : 'sections_unsupported';
  }
  if (s.appPermissionsUnsupported) return 'app_permissions_unsupported';
  if (s.appliedRevision === DEVICE_RESET_REVISION) return 'device_reset';
  if (s.appliedRevision || st === 'expired') return 'out_of_sync';
  return 'never_seen';
}

/** A configuration is on its way to the device or being applied: its latest config.apply hasn't finished. */
export function isApplying(s: ConfigStatus | null): boolean {
  return effectiveState(s) === 'applying';
}

/** One-line verdict for badges. Pure, so it can be unit-tested. */
export function summarizeStatus(s: ConfigStatus | null): { tone: 'ok' | 'warn' | 'alert' | 'idle'; label: string; state?: ConfigSyncState } {
  const canonical = effectiveState(s);
  const withState = (v: { tone: 'ok' | 'warn' | 'alert' | 'idle'; label: string }) => (s?.state ? { ...v, state: s.state } : v);
  switch (canonical) {
    case 'no_configuration':
    case 'wiped':
      return withState({ tone: 'idle', label: 'No configuration' });
    case 'unsupported':
      return withState({ tone: 'warn', label: 'Agent too old' });
    case 'in_sync':
      return withState({ tone: 'ok', label: 'In sync' });
    case 'in_sync_deferred':
      return withState({ tone: 'warn', label: SOME_DEFERRED_LABEL });
    case 'applying':
      return withState({ tone: 'warn', label: 'Applying' });
    case 'apply_failed':
      return withState({ tone: 'alert', label: 'Apply failed' });
    case 'device_reset':
      return withState({ tone: 'warn', label: DEVICE_RESET_LABEL });
    case 'app_permissions_unsupported':
    case 'sections_unsupported':
    case 'out_of_sync':
      return withState({ tone: 'warn', label: 'Out of sync' });
    case 'never_seen':
      return withState({ tone: 'idle', label: 'Not reported yet' });
  }
}
