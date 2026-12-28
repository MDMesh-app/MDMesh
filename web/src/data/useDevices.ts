import { useCallback, useEffect, useRef, useState } from 'react';
import {
  searchDevices,
  type DeviceSearchRequest,
  type DeviceView,
  type ConfigurationLookup,
} from '../api/devices';
import { ApiError } from '../api/client';
import { apiErrorText } from '../api/errorText';
import { getSwr, setSwr } from './swrCache';

/** Server-side facets supported by POST /private/devices/search. */
export interface DeviceServerFilters {
  agentVersion?: string;
  configurationId?: number;
  groupId?: number;
  androidVersion?: string;
  kioskMode?: boolean;
}

export interface DevicesState {
  devices: DeviceView[];
  total: number;
  configurations: Record<string, ConfigurationLookup>;
  loading: boolean;
  error: string | null;
  /** The list is a server's answer: false before the first one, after a failure, and while a retry of it runs. */
  known: boolean;
  /** The search value the shown list answers (the latest request's, once its answer is in). */
  query: string;
  /** The agentVersion filter the shown list answers (empty string when unfiltered). */
  agentVersion: string;
  /** The full server filter set the shown list answers. */
  serverFilters: DeviceServerFilters;
  /** Loads the list for `value` and optional server filters (or a legacy agentVersion string). */
  reload: (value?: string, filters?: string | DeviceServerFilters) => Promise<void>;
}

/** The generic load failure (no reason known): ErrorState says "Couldn't load …" without repeating it. */
export const LOAD_DEVICES_FAILED = 'Failed to load devices.';

function messageFor(err: unknown): string {
  if (err instanceof ApiError) {
    if (err.httpStatus === 401 || err.httpStatus === 403)
      return 'Your session has expired. Sign in again.';
    return apiErrorText(err) || LOAD_DEVICES_FAILED;
  }
  return LOAD_DEVICES_FAILED;
}

function normalizeServerFilters(input?: string | DeviceServerFilters): DeviceServerFilters {
  if (!input) return {};
  if (typeof input === 'string') return input ? { agentVersion: input } : {};
  const out: DeviceServerFilters = {};
  if (input.agentVersion) out.agentVersion = input.agentVersion;
  if (typeof input.configurationId === 'number' && Number.isFinite(input.configurationId) && input.configurationId > 0) {
    out.configurationId = input.configurationId;
  }
  if (typeof input.groupId === 'number' && Number.isFinite(input.groupId) && input.groupId > 0) {
    out.groupId = input.groupId;
  }
  if (input.androidVersion) out.androidVersion = input.androidVersion;
  if (typeof input.kioskMode === 'boolean') out.kioskMode = input.kioskMode;
  return out;
}

interface CachedDevices {
  devices: DeviceView[];
  total: number;
  configurations: Record<string, ConfigurationLookup>;
  query: string;
  serverFilters: DeviceServerFilters;
}

const swrKey = (pageSize: number, value: string, filters: DeviceServerFilters) =>
  `devices:${JSON.stringify([
    pageSize,
    value,
    filters.agentVersion ?? '',
    filters.configurationId ?? null,
    filters.groupId ?? null,
    filters.androidVersion ?? '',
    filters.kioskMode ?? null,
  ])}`;

export function useDevices(
  initialValue = '',
  pageSize = 1000,
  initialFilters?: DeviceServerFilters,
): DevicesState {
  const initNorm = normalizeServerFilters(initialFilters);
  const cacheKey = swrKey(pageSize, initialValue, initNorm);
  const warm = getSwr<CachedDevices>(cacheKey);
  const [devices, setDevices] = useState<DeviceView[]>(() => warm?.devices ?? []);
  const [total, setTotal] = useState(() => warm?.total ?? 0);
  const [configurations, setConfigurations] = useState<Record<string, ConfigurationLookup>>(
    () => warm?.configurations ?? {},
  );
  const [loading, setLoading] = useState(() => !warm);
  const [error, setError] = useState<string | null>(null);
  const [known, setKnown] = useState(() => !!warm);
  const [query, setQuery] = useState(() => warm?.query ?? initialValue);
  const [serverFilters, setServerFilters] = useState<DeviceServerFilters>(() => warm?.serverFilters ?? initNorm);
  // Every request takes the next number; only the latest one's answer is applied, so a slow earlier search can
  // never overwrite a newer one (or a list loaded after unmount, which bumps it too).
  const seq = useRef(0);
  useEffect(() => () => void (seq.current += 1), []);

  const reload = useCallback(
    async (value = '', rawFilters?: string | DeviceServerFilters) => {
      const filters = normalizeServerFilters(rawFilters);
      const mine = ++seq.current;
      const key = swrKey(pageSize, value, filters);
      const hit = getSwr<CachedDevices>(key);
      // Only show a blocking loading state when we have no warm data for this query yet.
      if (hit) {
        setDevices(hit.devices);
        setTotal(hit.total);
        setConfigurations(hit.configurations);
        setQuery(hit.query);
        setServerFilters(hit.serverFilters);
        setKnown(true);
      } else {
        setLoading(true);
      }
      setError(null);
      try {
        const req: DeviceSearchRequest = { value, pageSize };
        if (filters.agentVersion) req.agentVersion = filters.agentVersion;
        if (filters.configurationId != null) req.configurationId = filters.configurationId;
        if (filters.groupId != null) req.groupId = filters.groupId;
        if (filters.androidVersion) req.androidVersion = filters.androidVersion;
        if (typeof filters.kioskMode === 'boolean') req.kioskMode = filters.kioskMode;
        const res = await searchDevices(req);
        if (mine !== seq.current) return;
        const items = res.devices?.items ?? [];
        const totalCount = res.devices?.totalItemsCount ?? 0;
        const cfgs = res.configurations ?? {};
        setSwr<CachedDevices>(key, {
          devices: items,
          total: totalCount,
          configurations: cfgs,
          query: value,
          serverFilters: filters,
        });
        setDevices(items);
        setTotal(totalCount);
        setConfigurations(cfgs);
        setQuery(value);
        setServerFilters(filters);
        setKnown(true);
      } catch (err) {
        if (mine !== seq.current) return;
        setError(messageFor(err));
        if (!hit) {
          setKnown(false);
          setDevices([]);
          setTotal(0);
        }
        setQuery(value);
        setServerFilters(filters);
      } finally {
        if (mine === seq.current) setLoading(false);
      }
    },
    [pageSize],
  );

  useEffect(() => {
    void reload(initialValue, initNorm);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [reload]);

  return {
    devices,
    total,
    configurations,
    loading,
    error,
    known,
    query,
    agentVersion: serverFilters.agentVersion ?? '',
    serverFilters,
    reload,
  };
}
