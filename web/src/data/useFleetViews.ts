import { useCallback, useEffect, useMemo, useState } from 'react';
import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import { getDeviceState } from '../api/commands';
import type { DeviceView } from '../api/devices';
import type { Presence } from './fleetHealth';
import { getSwr, setSwr } from './swrCache';
import type { DeviceKind } from '../ui';

export interface FleetViewFilter {
  q: string;
  status: 'all' | Presence;
  type: 'all' | DeviceKind;
  configFilter: string;
  android: string;
  lowBatteryOnly: boolean;
}

export interface SavedFleetView {
  id: string;
  name: string;
  builtin?: boolean;
  filter: FleetViewFilter;
}

const STORAGE_KEY = 'mdmesh-v2-saved-fleet-views';

export const EMPTY_VIEW_FILTER: FleetViewFilter = {
  q: '',
  status: 'all',
  type: 'all',
  configFilter: 'all',
  android: 'all',
  lowBatteryOnly: false,
};

const builtinViewMessages = defineMessages<
  Record<'all' | 'kiosks' | 'lowBattery' | 'attention' | 'offline', NoMessageValues>
>({
  all: { id: 'devices.views.builtin.all', defaultMessage: 'All fleet' },
  kiosks: { id: 'devices.views.builtin.kiosks', defaultMessage: 'Kiosks' },
  lowBattery: { id: 'devices.views.builtin.lowBattery', defaultMessage: 'Low battery' },
  attention: { id: 'devices.views.builtin.attention', defaultMessage: 'Needs attention' },
  offline: { id: 'devices.views.builtin.offline', defaultMessage: 'Offline' },
});

const BUILTIN_SPECS: readonly { id: string; key: keyof typeof builtinViewMessages; filter: FleetViewFilter }[] = [
  { id: 'builtin:all', key: 'all', filter: { ...EMPTY_VIEW_FILTER } },
  { id: 'builtin:kiosks', key: 'kiosks', filter: { ...EMPTY_VIEW_FILTER, type: 'kiosk' } },
  { id: 'builtin:lowBattery', key: 'lowBattery', filter: { ...EMPTY_VIEW_FILTER, lowBatteryOnly: true } },
  { id: 'builtin:attention', key: 'attention', filter: { ...EMPTY_VIEW_FILTER, status: 'attention' } },
  { id: 'builtin:offline', key: 'offline', filter: { ...EMPTY_VIEW_FILTER, status: 'offline' } },
];

export const BUILTIN_FLEET_VIEWS: readonly SavedFleetView[] = BUILTIN_SPECS.map((s) => ({
  id: s.id,
  name: builtinViewMessages[s.key].defaultMessage as string,
  builtin: true,
  filter: s.filter,
}));

export const LOW_BATTERY_THRESHOLD = 25;

function readSavedViews(): SavedFleetView[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    return parsed.filter(
      (v): v is SavedFleetView =>
        v && typeof v === 'object' && typeof v.id === 'string' && typeof v.name === 'string' && v.filter && typeof v.filter === 'object',
    );
  } catch {
    return [];
  }
}

function writeSavedViews(views: SavedFleetView[]) {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(views));
  } catch {
    // Ignore quota/storage errors.
  }
}

export function sameViewFilter(a: FleetViewFilter, b: FleetViewFilter): boolean {
  return (
    a.q.trim() === b.q.trim() &&
    a.status === b.status &&
    a.type === b.type &&
    a.configFilter === b.configFilter &&
    a.android === b.android &&
    a.lowBatteryOnly === b.lowBatteryOnly
  );
}

/**
 * Saved Fleet Views (#5): combines built-in smart segments with user-saved named filter combinations persisted in
 * localStorage.
 */
export function useFleetViews() {
  const intl = useIntl();
  const [custom, setCustom] = useState<SavedFleetView[]>(() => readSavedViews());
  const builtins = useMemo<SavedFleetView[]>(
    () =>
      BUILTIN_SPECS.map((s) => ({
        id: s.id,
        name: intl.formatMessage(builtinViewMessages[s.key]),
        builtin: true,
        filter: s.filter,
      })),
    [intl],
  );

  const saveView = useCallback((name: string, filter: FleetViewFilter) => {
    const trimmed = name.trim();
    if (!trimmed) return;
    const entry: SavedFleetView = {
      id: `custom:${Date.now()}`,
      name: trimmed,
      filter: { ...filter, q: filter.q.trim() },
    };
    setCustom((prev) => {
      const next = [...prev, entry];
      writeSavedViews(next);
      return next;
    });
    return entry;
  }, []);

  const removeView = useCallback((id: string) => {
    setCustom((prev) => {
      const next = prev.filter((v) => v.id !== id);
      writeSavedViews(next);
      return next;
    });
  }, []);

  return {
    views: [...builtins, ...custom],
    saveView,
    removeView,
  };
}

/**
 * Quietly probes battery percentages for up to 24 active devices so the "Low battery" smart segment works honestly
 * against real `/state` data without hammering the server.
 */
const BATTERY_CACHE_KEY = 'fleet:batteryLevels';

export function useFleetBattery(devices: readonly DeviceView[], enabled = true): ReadonlyMap<number, number> {
  const [levels, setLevels] = useState<Map<number, number>>(
    () => new Map(getSwr<Array<[number, number]>>(BATTERY_CACHE_KEY) ?? []),
  );
  const key = enabled
    ? devices
        .filter((d) => d.wipedAt == null)
        .slice(0, 24)
        .map((d) => `${d.id}:${d.number}`)
        .join(',')
    : '';

  useEffect(() => {
    if (!enabled || !key) return;
    let cancelled = false;
    const targets = devices.filter((d) => d.wipedAt == null).slice(0, 24);
    void Promise.allSettled(
      targets.map(async (d) => {
        const st = await getDeviceState(d.number);
        return { id: d.id, battery: st && typeof st.battery === 'number' && st.battery >= 0 ? Math.round(st.battery) : null };
      }),
    ).then((results) => {
      if (cancelled) return;
      const next = new Map<number, number>();
      for (const r of results) {
        if (r.status === 'fulfilled' && r.value.battery !== null) {
          next.set(r.value.id, r.value.battery);
        }
      }
      setSwr(BATTERY_CACHE_KEY, [...next.entries()]);
      setLevels(next);
    });
    return () => {
      cancelled = true;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [enabled, key]);

  return levels;
}
