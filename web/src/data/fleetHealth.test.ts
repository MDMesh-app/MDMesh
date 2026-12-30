import { describe, expect, it } from 'vitest';
import { DEVICE_RESET_LABEL, type ConfigSyncSummary } from '../api/configSync';
import type { DeviceView } from '../api/devices';
import {
  ISSUE_REASON,
  countFleet,
  effectiveQuietWindow,
  isCleanSummary,
  isCurrentlyQuiet,
  isInOpeningGrace,
  isOutsideSchedule,
  issueKind,
  nextScheduleBoundaryMs,
  presenceOf,
  scheduleDelayFor,
  suspectDevices,
} from './fleetHealth';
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

describe('connectivity schedule quiet presence and delay helpers', () => {
  const MIN = 60_000;
  const HOUR = 60 * MIN;
  // Quiet window: 15:45 -> 07:15 next day (15.5 hours)
  const QUIET_FROM = NOW;
  const QUIET_UNTIL = NOW + 15 * HOUR + 30 * MIN;
  const WINDOW = { quietFrom: QUIET_FROM, quietUntil: QUIET_UNTIL };

  it('isCurrentlyQuiet triggers immediately at closing even if the device checked in 5 minutes earlier', () => {
    expect(isCurrentlyQuiet(WINDOW, QUIET_FROM - 1)).toBe(false);
    expect(isCurrentlyQuiet(WINDOW, QUIET_FROM)).toBe(true);
    expect(isCurrentlyQuiet(WINDOW, QUIET_FROM + 5 * MIN)).toBe(true);
    expect(isCurrentlyQuiet(WINDOW, QUIET_UNTIL - 1)).toBe(true);
    expect(isCurrentlyQuiet(WINDOW, QUIET_UNTIL)).toBe(false);
    expect(isCurrentlyQuiet({ quietFrom: QUIET_UNTIL, quietUntil: QUIET_FROM }, QUIET_FROM)).toBe(false);
    expect(isCurrentlyQuiet({ quietFrom: null, quietUntil: null }, QUIET_FROM)).toBe(false);
  });

  it('keeps a dead-before-close device Offline overnight instead of masking it as Outside schedule', () => {
    // Device died at noon (3h 45m before 15:45 close)
    const deadAtNoon = QUIET_FROM - 3 * HOUR - 45 * MIN;
    expect(isOutsideSchedule(deadAtNoon, WINDOW, QUIET_FROM + 2 * HOUR)).toBe(false);
    expect(presenceOf(deadAtNoon, false, QUIET_FROM + 2 * HOUR, undefined, WINDOW)).toBe('offline');
    // Still offline during opening grace too
    expect(isInOpeningGrace(deadAtNoon, WINDOW, QUIET_UNTIL + 5 * MIN)).toBe(false);
    expect(presenceOf(deadAtNoon, false, QUIET_UNTIL + 5 * MIN, undefined, WINDOW)).toBe('offline');
    // Boundary: 31 min before close is dead-before-close; 30 min before close is eligible
    expect(presenceOf(QUIET_FROM - ONLINE_WINDOW_MS - 1, false, QUIET_FROM + MIN, undefined, WINDOW)).toBe('offline');
    expect(presenceOf(QUIET_FROM - ONLINE_WINDOW_MS, false, QUIET_FROM + MIN, undefined, WINDOW)).toBe('outsideSchedule');
  });

  it('classifies a just-closed healthy device as outsideSchedule immediately, even if seen 5 min ago', () => {
    const seen5MinAgo = QUIET_FROM - 5 * MIN;
    const atClose = QUIET_FROM + MIN;
    expect(isCurrentlyQuiet(WINDOW, atClose)).toBe(true);
    expect(isOutsideSchedule(seen5MinAgo, WINDOW, atClose)).toBe(true);
    expect(presenceOf(seen5MinAgo, false, atClose, undefined, WINDOW)).toBe('outsideSchedule');
    expect(presenceOf(seen5MinAgo, true, atClose, undefined, WINDOW)).toBe('outsideSchedule');
    // A safety check-in during quiet hours keeps the device in outsideSchedule while quiet
    expect(presenceOf(QUIET_FROM + 2 * HOUR, false, QUIET_FROM + 2 * HOUR + 5 * MIN, undefined, WINDOW)).toBe(
      'outsideSchedule',
    );
    // Wiped always wins over outsideSchedule
    expect(presenceOf(seen5MinAgo, false, atClose, QUIET_FROM - 10 * MIN, WINDOW)).toBe('wiped');
  });

  it('uses opening grace ("Waiting for check-in") after quietUntil and ages out to offline at quietUntil + 30 min', () => {
    const seenBeforeClose = QUIET_FROM - 5 * MIN;
    const inGrace = QUIET_UNTIL + 10 * MIN;
    expect(isCurrentlyQuiet(WINDOW, inGrace)).toBe(false);
    expect(isInOpeningGrace(seenBeforeClose, WINDOW, inGrace)).toBe(true);
    expect(presenceOf(seenBeforeClose, false, inGrace, undefined, WINDOW)).toBe('outsideSchedule');
    expect(scheduleDelayFor({ ...WINDOW, lastUpdate: seenBeforeClose }, 'device.reboot', inGrace)).toEqual({
      kind: 'openingGrace',
    });

    // Once the device checks in at or after opening, it becomes online (or attention)
    expect(isInOpeningGrace(QUIET_UNTIL + 2 * MIN, WINDOW, inGrace)).toBe(false);
    expect(presenceOf(QUIET_UNTIL + 2 * MIN, false, inGrace, undefined, WINDOW)).toBe('online');
    expect(presenceOf(QUIET_UNTIL + 2 * MIN, true, inGrace, undefined, WINDOW)).toBe('attention');
    expect(scheduleDelayFor({ ...WINDOW, lastUpdate: QUIET_UNTIL + 2 * MIN }, 'device.reboot', inGrace)).toBeNull();

    // If still unseen at quietUntil + 30 min, it ages out to offline
    const afterGrace = QUIET_UNTIL + ONLINE_WINDOW_MS;
    expect(isInOpeningGrace(seenBeforeClose, WINDOW, afterGrace)).toBe(false);
    expect(presenceOf(seenBeforeClose, false, afterGrace, undefined, WINDOW)).toBe('offline');
    expect(scheduleDelayFor({ ...WINDOW, lastUpdate: seenBeforeClose }, 'device.lock', afterGrace)).toBeNull();
  });

  it('flags 60-minute ephemeral commands that will expire before the window opens', () => {
    const seenBeforeClose = QUIET_FROM - 5 * MIN;
    const dev = { ...WINDOW, lastUpdate: seenBeforeClose };
    // 2 hours before opening: ephemeral commands expire before opening
    const twoHoursBeforeOpen = QUIET_UNTIL - 2 * HOUR;
    for (const type of ['device.reboot', 'device.ring', 'device.ringStop', 'device.alert']) {
      expect(scheduleDelayFor(dev, type, twoHoursBeforeOpen)).toEqual({
        kind: 'quiet',
        quietUntil: QUIET_UNTIL,
        expiresBeforeOpening: true,
      });
    }
    // Non-ephemeral commands (7-day TTL) do NOT expire before opening
    for (const type of ['device.lock', 'device.wipe', 'app.install', 'kiosk.exit']) {
      expect(scheduleDelayFor(dev, type, twoHoursBeforeOpen)).toEqual({
        kind: 'quiet',
        quietUntil: QUIET_UNTIL,
        expiresBeforeOpening: false,
      });
    }
    // 45 minutes before opening: even ephemeral commands survive until opening
    const withinOneHour = QUIET_UNTIL - 45 * MIN;
    expect(scheduleDelayFor(dev, 'device.reboot', withinOneHour)).toEqual({
      kind: 'quiet',
      quietUntil: QUIET_UNTIL,
      expiresBeforeOpening: false,
    });
  });

  it('replaces stale DeviceView quiet bounds with explicit clears once DeviceState loads', () => {
    expect(effectiveQuietWindow(WINDOW, null, false)).toEqual(WINDOW);
    expect(effectiveQuietWindow(WINDOW, {}, true)).toEqual({ quietFrom: undefined, quietUntil: undefined });
    expect(effectiveQuietWindow(WINDOW, { quietFrom: null, quietUntil: null }, true)).toEqual({
      quietFrom: undefined,
      quietUntil: undefined,
    });
    const refreshed = { quietFrom: QUIET_FROM + HOUR, quietUntil: QUIET_UNTIL + HOUR };
    expect(effectiveQuietWindow(WINDOW, refreshed, true)).toEqual(refreshed);
  });

  it('counts outsideSchedule separately in countFleet and excludes quiet devices from suspectDevices', () => {
    const atClose = QUIET_FROM + 5 * MIN;
    const devices: DeviceView[] = [
      { id: 1, number: 'Q-1', configurationId: 3, lastUpdate: QUIET_FROM - 5 * MIN, ...WINDOW },
      { id: 2, number: 'O-1', configurationId: 3, lastUpdate: atClose - 2 * MIN },
      { id: 3, number: 'D-1', configurationId: 3, lastUpdate: QUIET_FROM - 3 * HOUR, ...WINDOW },
    ];
    const counts = countFleet(
      devices,
      (d) => presenceOf(d.lastUpdate, false, atClose, d.wipedAt, d),
      () => true,
    );
    expect(counts).toEqual({ online: 1, attention: 0, outsideSchedule: 1, offline: 1, wiped: 0, unchecked: 0 });
    const summary: ConfigSyncSummary[] = [
      { configurationId: 3, total: 3, inSync: 0, outOfSync: 3, unsupported: 0, neverSeen: 0 },
    ];
    expect(suspectDevices(devices, summary, atClose).map((d) => d.number)).toEqual(['O-1']);
  });

  it('includes quietUntil - 60m boundary in nextScheduleBoundaryMs for ephemeral commands only', () => {
    const justOverOneHourLeft = QUIET_UNTIL - (HOUR + 2_000);
    expect(nextScheduleBoundaryMs(WINDOW, justOverOneHourLeft, 'device.ring')).toBe(QUIET_UNTIL - HOUR);
    expect(nextScheduleBoundaryMs(WINDOW, justOverOneHourLeft, 'device.reboot')).toBe(QUIET_UNTIL - HOUR);
    expect(nextScheduleBoundaryMs(WINDOW, justOverOneHourLeft, 'device.lock')).toBe(QUIET_UNTIL);
    expect(nextScheduleBoundaryMs(WINDOW, justOverOneHourLeft)).toBe(QUIET_UNTIL);
    // Once under 60 minutes remaining, the next boundary is quietUntil itself
    const justUnderOneHourLeft = QUIET_UNTIL - (HOUR - 3_000);
    expect(nextScheduleBoundaryMs(WINDOW, justUnderOneHourLeft, 'device.ring')).toBe(QUIET_UNTIL);
  });
});
