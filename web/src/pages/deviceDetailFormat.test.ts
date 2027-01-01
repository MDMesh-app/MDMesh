import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { createIntl, createIntlCache } from 'react-intl';
import { describe, expect, it } from 'vitest';
import { DEVICE_RESET_REVISION } from '../api/configSync';
import { LOCATION_HISTORY_LIMIT } from '../api/deviceLocations';
import {
  EVENT_LABELS,
  EVENT_VERBS,
  LEGACY_KIOSK_CRASH_LOOP_DETAIL,
  eventDetail,
  eventDetailMessages,
  eventLabel,
  eventLabelMessages,
  eventVerbMessages,
} from '../data/deviceActivity';
import {
  formatDnsServers,
  MAC_RANDOMIZATION_MESSAGES,
  WIFI_SECURITY_MESSAGES,
  WIFI_STANDARD_MESSAGES,
  macRandomizationLabel,
  normalizeMac,
  wifiBandFrequency,
  wifiSecurityLabel,
  wifiStandardLabel,
} from '../data/networkTelemetry';
import { LOCATION_RANGES, eventTone, fixesCount, locationSince, networkLabel, rangePhrase, shortRevision } from './deviceDetailFormat';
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

describe('events that report a problem the agent handled', () => {
  const intl = createIntl({ locale: 'en', messages: {} }, createIntlCache());
  it.each(['appsNotHidden', 'launchersUnhidden', 'privateDnsFallback'])('%s is a warning on the device page and the Overview', (type) => {
    expect(eventTone(type)).toBe('warn');
    expect(eventView(intl, { id: 1, type, ts: 0, detail: 'x' }, {}).tone).toBe('warn');
  });
});

describe('kioskCrashLoop reopening-paused wording and warning presentation', () => {
  const intl = createIntl({ locale: 'en', messages: {} }, createIntlCache());
  const expectedDetail =
    'Repeated returns to the kiosk can follow Back presses or an app problem. Check whether the app stays open without input.';

  it('keeps warn severity on both Activity and Overview (distinct from kioskPinLockout alert)', () => {
    expect(eventTone('kioskCrashLoop')).toBe('warn');
    expect(eventTone('kioskPinLockout')).toBe('alert');
    expect(eventLabel(intl, 'kioskCrashLoop')).toBe('Kiosk paused automatic reopening');
    expect(eventDetail(intl, { type: 'kioskCrashLoop', detail: LEGACY_KIOSK_CRASH_LOOP_DETAIL })).toBe(expectedDetail);
    expect(eventDetail(intl, { type: 'kioskCrashLoop', detail: null })).toBe(expectedDetail);
    expect(eventDetail(intl, { type: 'kioskCrashLoop', detail: 'unfamiliar detail' })).toBe('unfamiliar detail');

    const legacyView = eventView(intl, { id: 1, type: 'kioskCrashLoop', ts: 0, detail: LEGACY_KIOSK_CRASH_LOOP_DETAIL }, {});
    expect(legacyView.tone).toBe('warn');
    expect(legacyView.what).toBe('paused automatic reopening of the kiosk app');
    expect(legacyView.detail).toBe(expectedDetail);

    const emptyView = eventView(intl, { id: 2, type: 'kioskCrashLoop', ts: 0, detail: null }, {});
    expect(emptyView.tone).toBe('warn');
    expect(emptyView.what).toBe('paused automatic reopening of the kiosk app');
    expect(emptyView.detail).toBe(expectedDetail);

    const customView = eventView(intl, { id: 3, type: 'kioskCrashLoop', ts: 0, detail: 'custom reason' }, {});
    expect(customView.tone).toBe('warn');
    expect(customView.detail).toBe('custom reason');

    expect(eventView(intl, { id: 4, type: 'kioskPinLockout', ts: 0, detail: null }, {}).tone).toBe('alert');
  });

  it('passes active intl locale through Overview eventView', () => {
    const de = createIntl(
      {
        locale: 'de',
        messages: {
          [eventLabelMessages.kioskCrashLoop.id!]: 'Kiosk hat automatisches Wiederöffnen pausiert',
          [eventVerbMessages.kioskCrashLoop.id!]: 'hat automatisches Wiederöffnen pausiert',
          [eventDetailMessages.kioskCrashLoop.id!]: 'Wiederholte Rückkehr zum Kiosk.',
        },
      },
      createIntlCache(),
    );
    const view = eventView(de, { id: 1, type: 'kioskCrashLoop', ts: 0, detail: LEGACY_KIOSK_CRASH_LOOP_DETAIL }, {});
    expect(view.what).toBe('hat automatisches Wiederöffnen pausiert');
    expect(view.detail).toBe('Wiederholte Rückkehr zum Kiosk.');
  });
});

describe('network telemetry shared vectors (proto/vectors/network-telemetry.json)', () => {
  const vectors = JSON.parse(
    readFileSync(resolve(import.meta.dirname, '../../../proto/vectors/network-telemetry.json'), 'utf8'),
  ) as {
    macAddresses: Array<{ in: string; out: string | null }>;
    networkTypes: string[];
    wifiMacRandomization: string[];
    wifiStandard: string[];
    wifiSecurityType: string[];
  };
  const intl = createIntl({ locale: 'en', messages: {} }, createIntlCache());

  it('normalizes and filters MAC addresses identically to the agent', () => {
    for (const { in: raw, out } of vectors.macAddresses) {
      expect(normalizeMac(raw), `MAC vector for "${raw}"`).toBe(out ?? undefined);
    }
    expect(normalizeMac(null)).toBeUndefined();
    expect(normalizeMac(123)).toBeUndefined();
  });

  it('has a display label for every networkType, randomization mode, Wi-Fi standard, and security token', () => {
    for (const t of vectors.networkTypes) {
      expect(networkLabel(t)).toBeTruthy();
      expect(networkLabel(t)).not.toBe(t);
    }
    for (const m of vectors.wifiMacRandomization) {
      expect(MAC_RANDOMIZATION_MESSAGES).toHaveProperty(m);
      expect(macRandomizationLabel(m, intl)).not.toBe(m);
    }
    for (const s of vectors.wifiStandard) {
      expect(WIFI_STANDARD_MESSAGES).toHaveProperty(s);
      expect(wifiStandardLabel(s, intl)).not.toBe(s);
    }
    for (const sec of vectors.wifiSecurityType) {
      expect(WIFI_SECURITY_MESSAGES).toHaveProperty(sec);
      expect(wifiSecurityLabel(sec, intl)).not.toBe(sec);
    }
    expect(wifiStandardLabel('futureStd', intl)).toBe('futureStd');
  });

  it('formats Wi-Fi frequency with its radio band and sanitizes DNS lists', () => {
    expect(wifiBandFrequency(2437)).toBe('2.4 GHz (2437 MHz)');
    expect(wifiBandFrequency(5180)).toBe('5 GHz (5180 MHz)');
    expect(wifiBandFrequency(5955)).toBe('6 GHz (5955 MHz)');
    expect(wifiBandFrequency(60480)).toBe('60 GHz (60480 MHz)');
    expect(wifiBandFrequency(900)).toBe('900 MHz');
    expect(wifiBandFrequency(0)).toBeUndefined();
    expect(wifiBandFrequency(undefined)).toBeUndefined();

    expect(formatDnsServers(['10.20.0.10', ' 10.20.0.11 '])).toBe('10.20.0.10, 10.20.0.11');
    expect(formatDnsServers(['10.20.0.10', 42, null, { bad: true }, '  '])).toBe('10.20.0.10');
    expect(formatDnsServers([])).toBeUndefined();
    expect(formatDnsServers('10.20.0.10')).toBeUndefined();
  });
});
