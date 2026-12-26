import { describe, expect, it } from 'vitest';
import { DEVICE_RESET_REVISION } from '../api/configSync';
import { LOCATION_HISTORY_LIMIT } from '../api/deviceLocations';
import { EVENT_LABELS, EVENT_VERBS } from '../data/deviceActivity';
import { LOCATION_RANGES, eventTone, fixesCount, locationSince, rangePhrase, shortRevision } from './deviceDetailFormat';
import { eventView } from './overview/eventView';

describe('the agent’s storage events (#220)', () => {
  it('are named and shown as warnings', () => {
    expect(EVENT_LABELS.storageRecovered).toBe('Storage recovered');
    expect(EVENT_LABELS.configReapplyFailed).toBe('Config re-apply failed');
    expect(EVENT_VERBS.storageRecovered).toBe('recovered damaged storage');
    expect(EVENT_VERBS.configReapplyFailed).toBe('failed to re-apply its configuration');
    expect(eventTone('storageRecovered')).toBe('warn');
    expect(eventTone('configReapplyFailed')).toBe('warn');
    expect(eventTone('kioskCrashLoop')).toBe('warn');
    expect(eventTone('wipeNotStarted')).toBe('warn');
    expect(eventTone('boot')).toBe('idle');
  });
});

describe('the location history range', () => {
  const now = Date.UTC(2026, 10, 4, 12);

  it('maps each range label to its hour value in order', () => {
    expect(LOCATION_RANGES.map((r) => [r.label.id, r.label.defaultMessage, r.value])).toEqual([
      ['device.location.range30m', '30m', 0.5],
      ['device.location.range1h', '1h', 1],
      ['device.location.range6h', '6h', 6],
      ['device.location.range12h', '12h', 12],
      ['device.location.range24h', '24h', 24],
      ['device.location.range3d', '3d', 72],
      ['device.location.range7d', '7d', 168],
      ['device.location.rangeAll', 'All', 0],
    ]);
  });

  it('asks for every fix for All, and for the fixes since `hours` ago otherwise', () => {
    const hour = 3600 * 1000;
    expect(locationSince(0, now)).toBe(0);
    expect(locationSince(0.5, now)).toBe(now - 30 * 60 * 1000);
    expect(locationSince(1, now)).toBe(now - hour);
    expect(locationSince(6, now)).toBe(now - 6 * hour);
    expect(locationSince(12, now)).toBe(now - 12 * hour);
    expect(locationSince(24, now)).toBe(now - 24 * hour);
    expect(locationSince(72, now)).toBe(now - 3 * 24 * hour);
    expect(locationSince(168, now)).toBe(now - 7 * 24 * hour);
    // Every range produces a whole-millisecond timestamp (the server parses `since` as Long).
    for (const r of LOCATION_RANGES) expect(Number.isInteger(locationSince(r.value, now))).toBe(true);
  });

  it('names each range in a sentence, and none for All', () => {
    expect(LOCATION_RANGES.map((r) => rangePhrase(r.value))).toEqual([
      'the last 30 minutes',
      'the last hour',
      'the last 6 hours',
      'the last 12 hours',
      'the last 24 hours',
      'the last 3 days',
      'the last 7 days',
      undefined,
    ]);
  });

  it('counts the fixes, and says when the server’s cap cut them', () => {
    expect(fixesCount(0, 1)).toBe('0 fixes');
    expect(fixesCount(1, 0)).toBe('1 fix');
    expect(fixesCount(LOCATION_HISTORY_LIMIT - 1, 24)).toBe('499 fixes');
    expect(fixesCount(LOCATION_HISTORY_LIMIT, 24)).toBe('newest 500 in this range');
    expect(fixesCount(LOCATION_HISTORY_LIMIT, 0)).toBe('newest 500 fixes');
  });
});

describe('a configuration revision for display', () => {
  it('shows 7 characters, the agent’s out-of-date marker in words, and a dash for none', () => {
    expect(shortRevision('8b04d7aa91c3e5f0')).toBe('8b04d7a');
    expect(shortRevision(DEVICE_RESET_REVISION)).toBe('Out of date');
    expect(shortRevision(null)).toBe('—');
    expect(shortRevision('')).toBe('—');
  });
});

describe('an eventsDropped event', () => {
  it('reads as a warning with its own wording', () => {
    expect(eventTone('eventsDropped')).toBe('warn');
    expect(EVENT_LABELS.eventsDropped).toBe('Events dropped');
    expect(EVENT_VERBS.eventsDropped).toBe('dropped events it could not send');
  });
});

describe('the enrollment hide’s events', () => {
  it.each(['appsNotHidden', 'launchersUnhidden'])('%s is a warning on the device page and the Overview', (type) => {
    expect(eventTone(type)).toBe('warn');
    expect(eventView({ id: 1, type, ts: 0, detail: 'x' }, {}).tone).toBe('warn');
  });
});
