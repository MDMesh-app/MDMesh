import { describe, expect, it } from 'vitest';
import { DEVICE_RESET_LABEL, type ConfigSyncSummary } from '../api/configSync';
import type { DeviceView } from '../api/devices';
import { ISSUE_REASON, isCleanSummary, issueKind, presenceOf, suspectDevices } from './fleetHealth';
import { ONLINE_WINDOW_MS } from './presence';

const NOW = 1_800_000_000_000;
const RECENT = NOW - 60_000;
const QUIET = NOW - ONLINE_WINDOW_MS - 60_000;

describe('presenceOf', () => {
  it('is offline, attention or online by the last check-in and a configuration issue', () => {
    expect(presenceOf(QUIET, false, NOW)).toBe('offline');
    expect(presenceOf(undefined, true, NOW)).toBe('offline');
    expect(presenceOf(RECENT, true, NOW)).toBe('attention');
    expect(presenceOf(RECENT, false, NOW)).toBe('online');
  });

  // #185: offline after 30 minutes with nothing, about three heartbeats, so a late heartbeat (Doze) stays online.
  it('stays online through a late check-in, and is offline after 30 minutes with nothing', () => {
    expect(presenceOf(NOW - 25 * 60_000, false, NOW)).toBe('online');
    expect(presenceOf(NOW - 30 * 60_000, false, NOW)).toBe('online');
    expect(presenceOf(NOW - 31 * 60_000, false, NOW)).toBe('offline');
  });

  // #137: the phone erases itself before it can report, so its last check-in says nothing.
  it('is wiped once the server delivered a factory reset, whatever the last check-in and configuration say', () => {
    const wipedAt = NOW - 2 * 3600_000;
    expect(presenceOf(RECENT, false, NOW, wipedAt)).toBe('wiped');
    expect(presenceOf(RECENT, true, NOW, wipedAt)).toBe('wiped');
    expect(presenceOf(QUIET, false, NOW, wipedAt)).toBe('wiped');
    expect(presenceOf(undefined, false, NOW, wipedAt)).toBe('wiped');
    expect(presenceOf(RECENT, false, NOW, undefined)).toBe('online');
  });
});

describe('isCleanSummary', () => {
  const row = (extra: Partial<ConfigSyncSummary>): ConfigSyncSummary => ({
    configurationId: 3, total: 0, inSync: 0, outOfSync: 0, unsupported: 0, neverSeen: 0, ...extra,
  });

  it('needs a live device: a row with only wiped devices vouches for nothing', () => {
    expect(isCleanSummary(row({ wiped: 1 }))).toBe(false);
    expect(isCleanSummary(row({ total: 1, inSync: 1, wiped: 1 }))).toBe(true);
  });

  it('rejects rows with failed or deferred devices while remaining compatible with older servers', () => {
    expect(isCleanSummary(row({ total: 1, inSync: 0, outOfSync: 1, failed: 1 }))).toBe(false);
    expect(isCleanSummary(row({ total: 1, inSync: 1, failed: 1 }))).toBe(false);
    expect(isCleanSummary(row({ total: 1, inSync: 1, deferred: 1 }))).toBe(false);
    expect(isCleanSummary(row({ total: 2, inSync: 1 }))).toBe(false);
    expect(isCleanSummary(row({ total: 2, inSync: 2 }))).toBe(true);
  });
});

describe('issueKind with canonical state', () => {
  it('maps canonical state values directly without inspecting labels', () => {
    expect(issueKind({ tone: 'alert', label: 'Apply failed', state: 'apply_failed' })).toBe('failed');
    expect(issueKind({ tone: 'warn', label: 'Out of sync', state: 'out_of_sync' })).toBe('outOfSync');
    expect(issueKind({ tone: 'warn', label: 'Out of sync', state: 'app_permissions_unsupported' })).toBe('outOfSync');
    expect(issueKind({ tone: 'warn', label: 'Out of sync', state: 'sections_unsupported' })).toBe('outOfSync');
    expect(issueKind({ tone: 'warn', label: 'Agent too old', state: 'unsupported' })).toBe('agentTooOld');
    expect(issueKind({ tone: 'warn', label: 'In sync (some settings deferred)', state: 'in_sync_deferred' })).toBe('deferred');
    expect(issueKind({ tone: 'warn', label: DEVICE_RESET_LABEL, state: 'device_reset' })).toBe('reset');
    expect(issueKind({ tone: 'ok', label: 'In sync', state: 'in_sync' })).toBeNull();
    expect(issueKind({ tone: 'warn', label: 'Applying', state: 'applying' })).toBeNull();
    expect(issueKind({ tone: 'idle', label: 'Not reported yet', state: 'never_seen' })).toBeNull();
    expect(issueKind({ tone: 'idle', label: 'No configuration', state: 'wiped' })).toBeNull();
  });
});

describe('suspectDevices', () => {
  const summary: ConfigSyncSummary[] = [
    { configurationId: 3, total: 3, inSync: 1, outOfSync: 2, unsupported: 0, neverSeen: 0 },
  ];
  const device = (id: number, extra: Partial<DeviceView> = {}): DeviceView => ({
    id,
    number: `WH-${id}`,
    configurationId: 3,
    lastUpdate: RECENT,
    ...extra,
  });

  it('leaves out wiped devices, even one whose last check-in is recent: they can’t need attention', () => {
    const list = [device(1), device(2, { wipedAt: RECENT }), device(3, { lastUpdate: QUIET })];
    expect(suspectDevices(list, summary, NOW).map((d) => d.id)).toEqual([1]);
  });
});

describe('a configuration out of date on the device', () => {
  it('is an issue with a neutral reason, not the Wi-Fi self-heal', () => {
    expect(issueKind({ tone: 'warn', label: DEVICE_RESET_LABEL })).toBe('reset');
    expect(ISSUE_REASON.reset).toBe('Configuration out of date on the device');
  });
});
