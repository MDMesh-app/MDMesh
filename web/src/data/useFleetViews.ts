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
  group?: string;
  android: string;
  agentVersion: string;
  dupOnly?: boolean;
  lowBatteryOnly: boolean;
  batteryMax?: number | null;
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
  group: 'all',
  android: 'all',
  agentVersion: 'all',
  dupOnly: false,
  lowBatteryOnly: false,
  batteryMax: null,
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
  { id: 'builtin:lowBattery', key: 'lowBattery', filter: { ...EMPTY_VIEW_FILTER, lowBatteryOnly: true, batteryMax: 25 } },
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

const VALID_STATUSES = new Set<FleetViewFilter['status']>(['all', 'online', 'attention', 'outsideSchedule', 'offline', 'wiped']);
const VALID_TYPES = new Set<FleetViewFilter['type']>(['all', 'kiosk', 'signage', 'tablet', 'phone', 'scanner']);

function sanitizeFilter(raw: unknown): FleetViewFilter {
  if (!raw || typeof raw !== 'object') return { ...EMPTY_VIEW_FILTER };
  const f = raw as Record<string, unknown>;
  const lowBatteryOnly = typeof f.lowBatteryOnly === 'boolean' ? f.lowBatteryOnly : EMPTY_VIEW_FILTER.lowBatteryOnly;
  const rawBat = typeof f.batteryMax === 'number' && Number.isInteger(f.batteryMax) && f.batteryMax >= 1 && f.batteryMax <= 100
    ? f.batteryMax
    : lowBatteryOnly
      ? LOW_BATTERY_THRESHOLD
      : null;
  return {
    q: typeof f.q === 'string' ? f.q : EMPTY_VIEW_FILTER.q,
    status:
      typeof f.status === 'string' && VALID_STATUSES.has(f.status as FleetViewFilter['status'])
        ? (f.status as FleetViewFilter['status'])
        : EMPTY_VIEW_FILTER.status,
    type:
      typeof f.type === 'string' && VALID_TYPES.has(f.type as FleetViewFilter['type'])
        ? (f.type as FleetViewFilter['type'])
        : EMPTY_VIEW_FILTER.type,
    configFilter: typeof f.configFilter === 'string' ? f.configFilter : EMPTY_VIEW_FILTER.configFilter,
    group: typeof f.group === 'string' && f.group !== '' ? f.group : 'all',
    android: typeof f.android === 'string' ? f.android : EMPTY_VIEW_FILTER.android,
    agentVersion:
      typeof f.agentVersion === 'string' && f.agentVersion !== '' ? f.agentVersion : EMPTY_VIEW_FILTER.agentVersion,
    dupOnly: typeof f.dupOnly === 'boolean' ? f.dupOnly : false,
    lowBatteryOnly: rawBat !== null,
    batteryMax: rawBat,
  };
}

function readSavedViews(): SavedFleetView[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    const views: SavedFleetView[] = [];
    for (const v of parsed) {
      if (!v || typeof v !== 'object') continue;
      const entry = v as Record<string, unknown>;
      if (typeof entry.id !== 'string' || typeof entry.name !== 'string') continue;
      if (!entry.filter || typeof entry.filter !== 'object') continue;
      views.push({
        id: entry.id,
        name: entry.name,
        filter: sanitizeFilter(entry.filter),
      });
    }
    return views;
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
  const aBat = a.batteryMax ?? (a.lowBatteryOnly ? LOW_BATTERY_THRESHOLD : null);
  const bBat = b.batteryMax ?? (b.lowBatteryOnly ? LOW_BATTERY_THRESHOLD : null);
  return (
    a.q.trim() === b.q.trim() &&
    a.status === b.status &&
    a.type === b.type &&
    a.configFilter === b.configFilter &&
    (a.group ?? 'all') === (b.group ?? 'all') &&
    a.android === b.android &&
    a.agentVersion === b.agentVersion &&
    Boolean(a.dupOnly) === Boolean(b.dupOnly) &&
    aBat === bBat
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
