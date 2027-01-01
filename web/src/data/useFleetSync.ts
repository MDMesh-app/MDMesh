// Fleet presence + configuration-sync state for a device list (the Devices list, table and cards), on the shared
// fleet health rules (fleetHealth.ts). It mirrors the v0.3 console's DashboardPage probe:
//   1. one GET agent/configurations/syncSummary;
//   2. a configuration whose devices are all in sync (nothing out of sync, unsupported, never seen or deferred)
//      makes every device in it "In sync" without asking per device;
//   3. online devices in the other ("suspect") configurations are probed one request each, capped;
//   4. rows on screen whose state is still unknown are probed too (bounded by the page size).
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { getConfigStatus, getSyncSummary, summarizeStatus, type ConfigStatus } from '../api/configSync';
import type { DeviceView } from '../api/devices';
import { isOnline } from './presence';
import { getSwr, setSwr } from './swrCache';
import {
  ATTENTION_PROBE_CAP,
  isCleanSummary,
  isConfigIssue,
  isOutsideSchedule,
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
  /** The answers for this list are still coming in, so a check that isn't complete may yet be. */
  asking: boolean;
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

/** Whether a device has answered (or failed) a question asked after this one. */
const heardSince = (heard: ReadonlyMap<number, number>, id: number, question: number) => (heard.get(id) ?? 0) > question;

const FLEET_SYNC_CACHE_KEY = 'fleetSync:results';

export function useFleetSync(devices: DeviceView[], loading: boolean, visible: DeviceView[]): FleetSync {
  const warmResults = getSwr<Record<number, Answer>>(FLEET_SYNC_CACHE_KEY);
  const [summary, setSummary] = useState<'pending' | 'failed' | 'answered'>(() => (warmResults ? 'answered' : 'pending'));
  /** The last answer about each device, its own or its clean configuration's. */
  const [results, setResults] = useState<Record<number, Answer>>(() => warmResults ?? {});
  const [failed, setFailed] = useState<Record<number, true>>({});
  /**
   * The list whose answers are all in (the summary's, then those of the suspects and the rows on screen): any other is
   * still being asked about.
   */
  const [settled, setSettled] = useState<DeviceView[] | null>(null);
  const asking = settled !== devices;
  const requested = useRef<Set<number>>(new Set());
  const generation = useRef(0);
  /** Questions are numbered as they are asked: the summary's, and each device's. */
  const questions = useRef(0);
  /** The latest question each device has answered or failed. What comes back to an earlier one is out of date. */
  const heard = useRef(new Map<number, number>());
  const onScreen = useRef(visible);
  onScreen.current = visible;
  const listed = useRef(devices);
  listed.current = devices;
  const last = useRef(results);
  last.current = results;
  /** Something was known of this list when it came (a reload, a search), to go by until the new answers are in. */
  const again = useMemo(
    () => devices.some((d) => d.configurationId != null && last.current[d.id]?.configurationId === d.configurationId),
    [devices],
  );

  /**
   * Asks about one device. Its answer replaces what was known; so does none, unless `keep`. Two questions can be out
   * at once (Sync now during the check), and the one asked last has the last word.
   */
  const ask = useCallback((d: DeviceView, keep = false): Promise<void> => {
    const gen = generation.current;
    const question = ++questions.current;
    return getConfigStatus(d.number).then(
      (s) => {
        const configurationId = d.configurationId;
        if (gen !== generation.current || configurationId == null || heardSince(heard.current, d.id, question)) return;
        heard.current.set(d.id, question);
        setResults((r) => ({ ...r, [d.id]: { configurationId, verdict: summarize(d, s) } }));
      },
      () => {
        if (gen !== generation.current || keep || heardSince(heard.current, d.id, question)) return;
        heard.current.set(d.id, question);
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
      return Promise.all(todo.map((d) => ask(d)));
    },
    [ask],
  );

  const syncOf = useCallback(
    (d: DeviceView): SyncVerdict | undefined => {
      if (d.configurationId == null) return NO_CONFIGURATION;
      const r = results[d.id];
      return r?.configurationId === d.configurationId ? r.verdict : undefined;
    },
    [results],
  );

  // A new device list (load, search, bulk change) is asked about afresh. What was known of a device still in the same
  // configuration stands until its new answer, so the counts don't go blank, or healthy, on every reload. A layout
  // effect: no frame shows the new list with the old list's check.
  useLayoutEffect(() => {
    if (loading) return;
    const gen = ++generation.current;
    requested.current = new Set();
    setFailed({});
    setSummary('pending');
    const question = ++questions.current;
    getSyncSummary()
      .then(
        (list) => {
          if (gen !== generation.current) return;
          const clean = new Set((list ?? []).filter(isCleanSummary).map((s) => s.configurationId));
          const suspects = suspectDevices(devices, list ?? []).slice(0, ATTENTION_PROBE_CAP);
          const rows = onScreen.current.filter((d) => d.configurationId != null && !clean.has(d.configurationId));
          // Only the devices asked again now keep their last answer: the summary speaks for the rest, or nothing does.
          // A device that answered for itself since the summary was asked knows better.
          const askedAgain = new Set([...suspects, ...rows].map((d) => d.id));
          setResults((r) => {
            const next = { ...r };
            for (const { id, configurationId } of devices) {
              if (heardSince(heard.current, id, question)) continue;
              if (configurationId != null && clean.has(configurationId)) next[id] = { configurationId, verdict: IN_SYNC };
              else if (!askedAgain.has(id)) delete next[id];
            }
            return next;
          });
          setSummary('answered');
          return Promise.all([probe(suspects), probe(rows)]);
        },
        () => {
          if (gen !== generation.current) return;
          // Nothing is known now but what devices said since; the rows on screen may still answer for themselves.
          setResults((r) => Object.fromEntries(Object.entries(r).filter(([id]) => heardSince(heard.current, Number(id), question))));
          setSummary('failed');
          return probe(onScreen.current);
        },
      )
      .then(() => {
        if (gen === generation.current) setSettled(devices);
      });
  }, [devices, loading, probe]);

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
      return presenceFor(d.lastUpdate, isConfigIssue(syncOf(d)), now, d.wipedAt, d);
    },
    [syncOf],
  );

  const check: SyncCheck = useMemo(() => {
    if (loading && devices.length === 0) return 'pending';
    const online = devices.filter(
      (d) => d.wipedAt == null && !isOutsideSchedule(d.lastUpdate, d) && isOnline(d.lastUpdate),
    );
    const unknown = online.filter((d) => syncOf(d) === undefined).length;
    if (unknown === 0) return 'complete';
    const none = unknown === online.length;
    if (asking && (!again || none || summary === 'failed')) return 'pending';
    return none || summary === 'failed' ? 'failed' : 'partial';
  }, [devices, loading, summary, asking, again, syncOf]);

  const askFailed = useCallback((d: DeviceView) => failed[d.id] === true, [failed]);
  const refresh = useCallback(
    (d: DeviceView) => {
      // The device as the list has it now: a Sync now can answer after a reload that found it in another configuration.
      const row = listed.current.find((x) => x.id === d.id);
      if (row) void ask(row, true);
    },
    [ask],
  );

  // Persist settled sync answers in SWR memory cache so returning to Devices renders immediately.
  useEffect(() => {
    if (Object.keys(results).length > 0) {
      setSwr(FLEET_SYNC_CACHE_KEY, results);
    }
  }, [results]);

  return { syncOf, askFailed, presenceOf, check, asking, refresh };
}
