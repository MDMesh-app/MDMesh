// Everything the Overview shows, loaded with the classic Dashboard's requests (device list, sync summary, capped
// per-device configStatus probes, events of the 12 most recently seen devices, and the command history of those with
// a command result in the feed) plus the active agent rollout, the app library (package → name for "installed an
// app") and the shell's shared supervisor status.
//
// Refreshes run only while the tab is visible. Each comes 60 s after the last one started (a Retry restarts the wait):
// the device list, the sync summary and the rollout (three
// requests), plus a configStatus probe for a device that has just become suspect. Every 5 min, on Retry, or when a
// device joins or leaves the fleet: everything, i.e. every suspect device re-probed and the activity feed's events
// reloaded. A failed refresh keeps the last good data and reports the error.
import { useCallback, useEffect, useRef, useState } from 'react';
import { listApplications } from '../../api/applications';
import { ApiError } from '../../api/client';
import { apiErrorText } from '../../api/errorText';
import { listCommandHistory, type CommandHistoryItem } from '../../api/commands';
import { getConfigStatus, getSyncSummary, summarizeStatus, type ConfigSyncSummary } from '../../api/configSync';
import { searchDevices, type ConfigurationLookup, type DeviceView } from '../../api/devices';
import { getEvents, type DeviceEvent } from '../../api/events';
import { getActiveRollout, type ActiveRollout } from '../../api/rollout';
import type { UpdateStatus } from '../../api/updates';
import { ATTENTION_PROBE_CAP, isConfigIssue, isOutsideSchedule, suspectDevices, type SyncCheck } from '../../data/fleetHealth';
import { isOnline } from '../../data/presence';
import { rolloutActive } from '../../data/rollout';
import { useSupervisor } from '../../data/useSupervisor';
import { LOAD_DEVICES_FAILED } from '../../data/useDevices';
import { getSwr, setSwr } from '../../data/swrCache';
import type { ConfigIssue } from './attention';

export const REFRESH_MS = 60_000;
/** The full refresh (every suspect re-probed, activity events reloaded). */
export const DEEP_REFRESH_MS = 5 * 60_000;
/** Devices whose events are fetched for the activity feed (per-device endpoint, so the fan-out is capped). */
const ACTIVITY_DEVICES = 12;
/** Merged events kept, so a filter still has enough rows to show 8. */
const ACTIVITY_KEEP = 60;

export interface ActivityItem {
  key: string;
  device: DeviceView;
  ev: DeviceEvent;
  /** The device's command history, when the feed has a command result of it (see eventDetail). */
  commands?: CommandHistoryItem[];
}

export interface OverviewData {
  devices: DeviceView[];
  total: number;
  configurations: Record<string, ConfigurationLookup>;
  /** True until the first device load settles. */
  loading: boolean;
  /** Message for the last failed device load (null when the last one worked). */
  error: string | null;
  /** When the device list last loaded successfully. */
  loadedAt: number | null;
  /** When the next refresh is due: 60 s after the last one started. Null before the first. */
  nextAt: number | null;
  /** Sync summary rows; null while loading or when the last request failed (see summaryFailed). */
  summary: ConfigSyncSummary[] | null;
  summaryFailed: boolean;
  issues: Record<number, ConfigIssue>;
  syncCheck: SyncCheck;
  /** Whether the last check answered for this device, in the configuration it is in now. */
  isChecked: (d: DeviceView) => boolean;
  /** Newest first; null while loading. */
  activity: ActivityItem[] | null;
  appNames: Record<string, string>;
  /** Supervisor status; null when it is unreachable (no supervisor in dev / source installs without it). */
  update: UpdateStatus | null;
  rollout: ActiveRollout | null;
  refresh: () => Promise<void>;
}

/** Same wording as the classic useDevices hook. */
function messageFor(err: unknown): string {
  if (err instanceof ApiError) {
    if (err.httpStatus === 401 || err.httpStatus === 403) return 'Your session has expired. Sign in again.';
    return apiErrorText(err) || LOAD_DEVICES_FAILED;
  }
  return LOAD_DEVICES_FAILED;
}

interface OverviewCache {
  devices: DeviceView[];
  total: number;
  configurations: Record<string, ConfigurationLookup>;
  loadedAt: number | null;
  summary: ConfigSyncSummary[] | null;
  issues: Record<number, ConfigIssue>;
  syncCheck: SyncCheck;
  checked: Array<[number, number]>;
  activity: ActivityItem[] | null;
  appNames: Record<string, string>;
  rollout: ActiveRollout | null;
}

const OVERVIEW_CACHE_KEY = 'overview:data';

export function useOverviewData(): OverviewData {
  const warm = getSwr<OverviewCache>(OVERVIEW_CACHE_KEY);
  const [devices, setDevices] = useState<DeviceView[]>(() => warm?.devices ?? []);
  const [total, setTotal] = useState(() => warm?.total ?? 0);
  const [configurations, setConfigurations] = useState<Record<string, ConfigurationLookup>>(
    () => warm?.configurations ?? {},
  );
  const [loading, setLoading] = useState(() => !warm);
  const [error, setError] = useState<string | null>(null);
  const [loadedAt, setLoadedAt] = useState<number | null>(() => warm?.loadedAt ?? null);
  const [summary, setSummary] = useState<ConfigSyncSummary[] | null>(() => warm?.summary ?? null);
  const [summaryFailed, setSummaryFailed] = useState(false);
  /** The summary on show, for a refresh to know whether it has one. */
  const shown = useRef(summary);
  shown.current = summary;
  const [issues, setIssues] = useState<Record<number, ConfigIssue>>(() => warm?.issues ?? {});
  const [syncCheck, setSyncCheck] = useState<SyncCheck>(() => warm?.syncCheck ?? 'pending');
  /** Devices the last check answered for (id → the configuration it was in). */
  const [checked, setChecked] = useState<ReadonlyMap<number, number>>(() => new Map(warm?.checked ?? []));
  const [activity, setActivity] = useState<ActivityItem[] | null>(() => warm?.activity ?? null);
  const [appNames, setAppNames] = useState<Record<string, string>>(() => warm?.appNames ?? {});
  const [rollout, setRollout] = useState<ActiveRollout | null>(() => warm?.rollout ?? null);
  /** When the latest refresh started: the next one is due REFRESH_MS later. */
  const [ranAt, setRanAt] = useState<number | null>(() => warm?.loadedAt ?? null);

  // The shell's supervisor status (kept 5 min fresh while the Overview is open); null while unreachable.
  const sup = useSupervisor(DEEP_REFRESH_MS);
  const update: UpdateStatus | null = sup.reachable ? sup.status : null;

  // Each refresh gets a generation; results of an older one (or after unmount) are dropped.
  const gen = useRef(0);
  /**
   * The activity feed's own generation, bumped when a full refresh sets a new feed (and on unmount): a command
   * history applies while the feed it was fetched for is the one shown, whatever light refresh ran meanwhile.
   */
  const feedGen = useRef(0);
  const lastRun = useRef(0);
  const lastDeep = useRef(0);
  /**
   * The last good list's devices, each with its configuration: a change (enrolled, deleted, moved to another
   * configuration, which the answers kept in `probed` say nothing about) forces a full refresh.
   */
  const fleetKey = useRef<string | null>(null);
  /** Last configStatus probe per device id (undefined: never probed), reused by the light refresh. */
  const probed = useRef(new Map<number, ConfigIssue | null>());
  /** Devices whose probe failed since the last full refresh (retried by the next full one). */
  const probeFailed = useRef(new Set<number>());

  const refresh = useCallback(async (force = false) => {
    const g = ++gen.current;
    const now = Date.now();
    lastRun.current = now;
    setRanAt(now);
    const live = () => gen.current === g;
    // No list yet (the first load, or a retry of it): the check is on its way again, whatever became of the last one.
    if (fleetKey.current === null && loadedAt === null) {
      setSyncCheck('pending');
      // An earlier summary still on show stays marked as one until a new one comes.
      if (!shown.current) setSummaryFailed(false);
    }

    // Side panel: independent of the device list, never blocks it.
    void getActiveRollout()
      .then((r) => live() && setRollout(rolloutActive(r) ? r : null))
      .catch(() => live() && setRollout(null));

    const summaryP = getSyncSummary().catch(() => null);
    let list: DeviceView[];
    try {
      const res = await searchDevices({ value: '', pageSize: 1000 });
      if (!live()) return;
      list = res.devices?.items ?? [];
      setDevices(list);
      setTotal(res.devices?.totalItemsCount ?? 0);
      setConfigurations(res.configurations ?? {});
      setError(null);
      setLoadedAt(Date.now());
    } catch (err) {
      if (!live()) return;
      setError(messageFor(err));
      // Keep the last good data; with none, the page shows its empty/error state.
      setActivity((a) => a ?? []);
      setSyncCheck((c) => (c === 'pending' ? 'failed' : c));
      // The sync tile needs only the summary: it shows it, or says it could not be checked, never "Checking" for good.
      void summaryP.then((sum) => {
        if (!live()) return;
        if (sum) setSummary(sum);
        setSummaryFailed(!sum);
      });
      return;
    } finally {
      if (live()) setLoading(false);
    }

    const key = list.map((d) => `${d.id}:${d.configurationId}`).sort().join(',');
    const deep = force || fleetKey.current !== key || now - lastDeep.current >= DEEP_REFRESH_MS;
    fleetKey.current = key;
    if (deep) {
      probed.current = new Map();
      probeFailed.current = new Set();
    }

    // Activity: the most recently seen devices' events, merged (full refresh only: 12 requests, then one command
    // history per device with a command result in the feed).
    if (list.length === 0) {
      setActivity([]);
      if (deep) lastDeep.current = now;
    } else if (deep) {
      const top = [...list].sort((a, b) => (b.lastUpdate ?? 0) - (a.lastUpdate ?? 0)).slice(0, ACTIVITY_DEVICES);
      void Promise.allSettled(top.map((d) => getEvents(d.number).then((evs) => ({ d, evs }))))
        .then((results) => {
          if (!live()) return;
          const items: ActivityItem[] = [];
          for (const r of results) {
            if (r.status !== 'fulfilled') continue;
            const { d, evs } = r.value;
            for (const ev of evs ?? []) items.push({ key: `${d.id}-${ev.id}`, device: d, ev });
          }
          items.sort((a, b) => b.ev.ts - a.ev.ts);
          const kept = items.slice(0, ACTIVITY_KEEP);
          const fg = ++feedGen.current;
          // Each device keeps the history the feed had for it until its fresh one comes, so rows that named their
          // command don't fall back to "Command #id" on every full refresh.
          setActivity((cur) => {
            const had = new Map<number, CommandHistoryItem[]>();
            for (const a of cur ?? []) if (a.commands) had.set(a.device.id, a.commands);
            return kept.map((a) => (had.has(a.device.id) ? { ...a, commands: had.get(a.device.id) } : a));
          });
          lastDeep.current = now; // a full refresh superseded before this point leaves the next one full too
          // Then a command result names its command, from its device's history: fetched only for the devices whose
          // kept events include one, each applied as it comes (a slow or failed one leaves its rows as they were).
          const withResults = [...new Set(kept.filter((a) => a.ev.type === 'commandResult').map((a) => a.device))];
          for (const d of withResults) {
            listCommandHistory(d.number)
              .then((commands: CommandHistoryItem[]) => {
                if (feedGen.current !== fg || !Array.isArray(commands)) return;
                setActivity((cur) => cur && cur.map((a) => (a.device.id === d.id ? { ...a, commands } : a)));
              })
              .catch(() => {});
          }
        })
        .catch(() => {});
    }

    // Configuration problems: online devices in a configuration the summary doesn't call clean are probed (capped),
    // so a healthy fleet costs one request. Between full refreshes only devices not probed since the last one are.
    const sum = await summaryP;
    if (!live()) return;
    if (!sum) {
      setSummaryFailed(true);
      setSyncCheck('failed');
      return;
    }
    setSummary(sum);
    setSummaryFailed(false);
    const suspects = suspectDevices(list, sum);
    const probe = suspects.slice(0, ATTENTION_PROBE_CAP);
    const cache = probed.current;
    const failedSet = probeFailed.current;
    const fresh = probe.filter((d) => !cache.has(d.id) && !failedSet.has(d.id));
    const results = await Promise.allSettled(
      fresh.map((d) => getConfigStatus(d.number).then((s) => ({ id: d.id, v: summarizeStatus(s) }))),
    );
    if (!live()) return;
    results.forEach((r, i) => {
      if (r.status !== 'fulfilled') failedSet.add(fresh[i].id);
      else cache.set(r.value.id, isConfigIssue(r.value.v) ? r.value.v : null);
    });
    const failed = probe.filter((d) => failedSet.has(d.id)).length;
    // Only devices that are still suspects keep an issue (a configuration the summary now calls clean clears it).
    const next: Record<number, ConfigIssue> = {};
    for (const d of probe) {
      const v = cache.get(d.id);
      if (v) next[d.id] = v;
    }
    setIssues(next);
    const unanswered = new Set(suspects.filter((d) => !cache.has(d.id) || !probe.includes(d)).map((d) => d.id));
    setChecked(
      new Map(
        list.flatMap((d) =>
          d.configurationId != null && !isOutsideSchedule(d.lastUpdate, d) && isOnline(d.lastUpdate) && !unanswered.has(d.id)
            ? [[d.id, d.configurationId]]
            : [],
        ),
      ),
    );
    setSyncCheck(suspects.length > probe.length || failed > 0 ? 'partial' : 'complete');
  }, []);

  // The next refresh, 60 s after the latest one started; a hidden tab skips it, and the return to the tab catches up.
  useEffect(() => {
    if (ranAt === null) return;
    const t = setTimeout(() => {
      if (document.visibilityState === 'visible') void refresh();
    }, ranAt + REFRESH_MS - Date.now());
    return () => clearTimeout(t);
  }, [ranAt, refresh]);

  // First load, and a refresh on return to a stale tab (a full one when due).
  useEffect(() => {
    void refresh();
    const onVisible = () => {
      if (document.visibilityState === 'visible' && Date.now() - lastRun.current >= REFRESH_MS) void refresh();
    };
    document.addEventListener('visibilitychange', onVisible);
    return () => {
      document.removeEventListener('visibilitychange', onVisible);
      gen.current++; // drop in-flight results
      feedGen.current++;
    };
  }, [refresh]);

  // The library, once: "installed an app com.acme.x" → the app's name.
  useEffect(() => {
    let on = true;
    listApplications()
      .then((apps) => {
        if (!on) return;
        const m: Record<string, string> = {};
        for (const a of apps ?? []) if (a.pkg && a.name) m[a.pkg] = a.name;
        setAppNames(m);
      })
      .catch(() => {
        /* names are a nicety; the package is shown instead */
      });
    return () => {
      on = false;
    };
  }, []);

  const isChecked = useCallback(
    (d: DeviceView) => d.configurationId == null || checked.get(d.id) === d.configurationId,
    [checked],
  );

  // Keep the latest settled overview snapshot warm in memory so returning to Overview renders instantly.
  useEffect(() => {
    if (loadedAt === null) return;
    setSwr<OverviewCache>(OVERVIEW_CACHE_KEY, {
      devices,
      total,
      configurations,
      loadedAt,
      summary,
      issues,
      syncCheck,
      checked: [...checked.entries()],
      activity,
      appNames,
      rollout,
    });
  }, [devices, total, configurations, loadedAt, summary, issues, syncCheck, checked, activity, appNames, rollout]);

  return {
    devices,
    total,
    configurations,
    loading,
    error,
    loadedAt,
    nextAt: ranAt === null ? null : ranAt + REFRESH_MS,
    summary,
    summaryFailed,
    issues,
    syncCheck,
    isChecked,
    activity,
    appNames,
    update,
    rollout,
    refresh: () => refresh(true),
  };
}
