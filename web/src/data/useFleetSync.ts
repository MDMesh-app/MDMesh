// Fleet presence + configuration-sync state for a device list (the Devices list, table and cards), on the shared
// fleet health rules (fleetHealth.ts). It mirrors the the v0.3 console's DashboardPage probe:
//   1. one GET agent/configurations/syncSummary;
//   2. a configuration whose devices are all in sync (nothing out of sync, unsupported, never seen or deferred)
//      makes every device in it "In sync" without asking per device;
//   3. online devices in the other ("suspect") configurations are probed one request each, capped;
//   4. rows on screen whose state is still unknown are probed too (bounded by the page size).
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { getConfigStatus, getSyncSummary, summarizeStatus, type ConfigStatus, type ConfigSyncSummary } from '../api/configSync';
import type { DeviceView } from '../api/devices';
import { isOnline } from './presence';
import {
  ATTENTION_PROBE_CAP,
  isCleanSummary,
  isConfigIssue,
  presenceOf as presenceFor,
  suspectDevices,
  type Presence,
  type SyncCheck,
  type SyncVerdict,
} from './fleetHealth';

const NO_CONFIGURATION: SyncVerdict = { tone: 'idle', label: 'No configuration' };
const IN_SYNC: SyncVerdict = { tone: 'ok', label: 'In sync' };
const NOT_REPORTED: SyncVerdict = { tone: 'idle', label: 'Not reported yet' };

export interface FleetSync {
  /** Known sync state (while a reload asks again, the last known one), or undefined while unknown. */
  syncOf: (d: DeviceView) => SyncVerdict | undefined;
  /** For a device with no known state: its question failed, so it isn't on its way any more. */
  askFailed: (d: DeviceView) => boolean;
  /** Online / attention (online with a configuration problem) / offline / wiped. */
  presenceOf: (d: DeviceView, now: number) => Presence;
  /** How complete the attention picture is (see SyncCheck). */
  check: SyncCheck;
  /** Re-ask one device (after "Sync now"). */
  refresh: (d: DeviceView) => void;
}

/** A device's answer, for the configuration it was in: it says nothing once the device has moved to another. */
interface Answer {
  configurationId: number;
  verdict: SyncVerdict;
}

/**
 * summarizeStatus, except that a device the list shows with a configuration never reads "No configuration": an
 * empty answer means the server has nothing from it yet.
 */
function summarize(d: DeviceView, s: ConfigStatus | null): SyncVerdict {
  if (d.configurationId != null && (!s || s.configurationId == null)) return NOT_REPORTED;
  return summarizeStatus(s);
}

export function useFleetSync(devices: DeviceView[], loading: boolean, visible: DeviceView[]): FleetSync {
  const [summary, setSummary] = useState<Map<number, ConfigSyncSummary> | 'pending' | 'failed'>('pending');
  const [results, setResults] = useState<Record<number, Answer>>({});
  const [failed, setFailed] = useState<Record<number, true>>({});
  /**
   * Whether the picture of this list is still being asked for: the summary, then the suspect devices. 'first' has no
   * earlier answer to go by; 'again' (a reload, a search) shows the last known ones until the new ones are in.
   */
  const [asking, setAsking] = useState<'first' | 'again' | false>('first');
  const requested = useRef<Set<number>>(new Set());
  const generation = useRef(0);
  const onScreen = useRef(visible);
  onScreen.current = visible;

  /** Asks about one device; its answer, or none, replaces what was known. */
  const ask = useCallback((d: DeviceView): Promise<void> => {
    const gen = generation.current;
    return getConfigStatus(d.number).then(
      (s) => {
        const configurationId = d.configurationId;
        if (gen !== generation.current || configurationId == null) return;
        setResults((r) => ({ ...r, [d.id]: { configurationId, verdict: summarize(d, s) } }));
      },
      () => {
        if (gen !== generation.current) return;
        setResults(({ [d.id]: _stale, ...rest }) => rest);
        setFailed((f) => ({ ...f, [d.id]: true }));
      },
    );
  }, []);

  /** Asks about the devices not asked yet; resolves once each has answered or failed. */
  const probe = useCallback(
    (list: DeviceView[]): Promise<unknown> => {
      const todo = list.filter((d) => d.configurationId != null && !requested.current.has(d.id));
      for (const d of todo) requested.current.add(d.id);
      return Promise.all(todo.map(ask));
    },
    [ask],
  );

  const syncOf = useCallback(
    (d: DeviceView): SyncVerdict | undefined => {
      if (d.configurationId == null) return NO_CONFIGURATION;
      const r = results[d.id];
      if (r && r.configurationId === d.configurationId) return r.verdict;
      if (summary instanceof Map) {
        const s = summary.get(d.configurationId);
        if (s && isCleanSummary(s)) return IN_SYNC;
      }
      return undefined;
    },
    [results, summary],
  );
  const known = useRef({ devices, syncOf });

  // A new device list (load, search, bulk change) is asked about afresh. What was known of a device still in the same
  // configuration stands until its new answer, so the counts don't go blank, or healthy, on every reload. A layout
  // effect: the old summary must not vouch, even for a frame, for a device this list shows in another configuration.
  useLayoutEffect(() => {
    if (loading) return;
    const gen = ++generation.current;
    const last: Record<number, Answer> = {};
    for (const d of known.current.devices) {
      const verdict = known.current.syncOf(d);
      if (verdict && d.configurationId != null) last[d.id] = { configurationId: d.configurationId, verdict };
    }
    const stands = devices.some((d) => d.configurationId != null && last[d.id]?.configurationId === d.configurationId);
    requested.current = new Set();
    setResults(last);
    setFailed({});
    setSummary('pending');
    setAsking(stands ? 'again' : 'first');
    getSyncSummary()
      .then(async (list) => {
        if (gen !== generation.current) return;
        const m = new Map<number, ConfigSyncSummary>();
        for (const s of list ?? []) m.set(s.configurationId, s);
        const suspects = suspectDevices(devices, list ?? []).slice(0, ATTENTION_PROBE_CAP);
        const clean = (d: DeviceView) => {
          const s = d.configurationId != null ? m.get(d.configurationId) : undefined;
          return s !== undefined && isCleanSummary(s);
        };
        const rows = onScreen.current.filter((d) => !clean(d));
        // Only the devices asked again now keep their last answer: the summary speaks for the rest, or nothing does.
        const again = new Set([...suspects, ...rows].map((d) => d.id));
        setResults((r) => Object.fromEntries(Object.entries(r).filter(([id]) => again.has(Number(id)))));
        setSummary(m);
        const asked = probe(suspects);
        void probe(rows);
        await asked;
        if (gen === generation.current) setAsking(false);
      })
      .catch(() => {
        if (gen !== generation.current) return;
        setResults({});
        setSummary('failed');
        setAsking(false);
      });
  }, [devices, loading, probe]);
  useLayoutEffect(() => {
    known.current = { devices, syncOf };
  }, [devices, syncOf]);

  // Rows on screen with an unknown state are asked about once the summary has answered (or failed).
  const visibleKey = visible.map((d) => d.id).join(',');
  useEffect(() => {
    if (summary === 'pending') return;
    void probe(visible.filter((d) => syncOf(d) === undefined));
    // visibleKey stands in for `visible`
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [visibleKey, summary, probe]);

  const presenceOf = useCallback(
    (d: DeviceView, now: number): Presence => {
      return presenceFor(d.lastUpdate, isConfigIssue(syncOf(d)), now, d.wipedAt);
    },
    [syncOf],
  );

  const check: SyncCheck = useMemo(() => {
    if (loading && devices.length === 0) return 'pending';
    if (!devices.some((d) => d.wipedAt == null && isOnline(d.lastUpdate) && syncOf(d) === undefined)) return 'complete';
    if (asking === 'first') return 'pending';
    return summary === 'failed' ? 'failed' : 'partial';
  }, [devices, loading, summary, asking, syncOf]);

  const askFailed = useCallback((d: DeviceView) => failed[d.id] === true, [failed]);

  const refresh = useCallback((d: DeviceView) => {
    const gen = generation.current;
    getConfigStatus(d.number)
      .then((s) => {
        const configurationId = d.configurationId;
        if (gen !== generation.current || configurationId == null) return;
        setResults((r) => ({ ...r, [d.id]: { configurationId, verdict: summarize(d, s) } }));
      })
      .catch(() => undefined);
  }, []);

  return { syncOf, askFailed, presenceOf, check, refresh };
}
