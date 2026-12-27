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
  /** Loads the list for `value` and optional `agentVersion`; an answer that arrives after a newer request's is dropped. */
  reload: (value?: string, agentVersion?: string) => Promise<void>;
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

interface CachedDevices {
  devices: DeviceView[];
  total: number;
  configurations: Record<string, ConfigurationLookup>;
  query: string;
  agentVersion: string;
}

const swrKey = (pageSize: number, value: string, agentVersion = '') =>
  agentVersion ? `devices:${pageSize}:${value}:av=${agentVersion}` : `devices:${pageSize}:${value}`;

export function useDevices(
  initialValue = '',
  pageSize = 1000,
): DevicesState {
  const cacheKey = swrKey(pageSize, initialValue);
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
  const [agentVersion, setAgentVersion] = useState(() => warm?.agentVersion ?? '');
  // Every request takes the next number; only the latest one's answer is applied, so a slow earlier search can
  // never overwrite a newer one (or a list loaded after unmount, which bumps it too).
  const seq = useRef(0);
  useEffect(() => () => void (seq.current += 1), []);

  const reload = useCallback(
    async (value = '', av = '') => {
      const mine = ++seq.current;
      const key = swrKey(pageSize, value, av);
      const hit = getSwr<CachedDevices>(key);
      // Only show a blocking loading state when we have no warm data for this query yet.
      if (hit) {
        setDevices(hit.devices);
        setTotal(hit.total);
        setConfigurations(hit.configurations);
        setQuery(hit.query);
        setAgentVersion(hit.agentVersion);
        setKnown(true);
      } else {
        setLoading(true);
      }
      setError(null);
      try {
        const req: DeviceSearchRequest = { value, pageSize };
        if (av) req.agentVersion = av;
        const res = await searchDevices(req);
        if (mine !== seq.current) return;
        const items = res.devices?.items ?? [];
        const totalCount = res.devices?.totalItemsCount ?? 0;
        const cfgs = res.configurations ?? {};
        setSwr<CachedDevices>(key, { devices: items, total: totalCount, configurations: cfgs, query: value, agentVersion: av });
        setDevices(items);
        setTotal(totalCount);
        setConfigurations(cfgs);
        setQuery(value);
        setAgentVersion(av);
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
        setAgentVersion(av);
      } finally {
        if (mine === seq.current) setLoading(false);
      }
    },
    [pageSize],
  );

  useEffect(() => {
    void reload(initialValue);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [reload]);

  return { devices, total, configurations, loading, error, known, query, agentVersion, reload };
}
