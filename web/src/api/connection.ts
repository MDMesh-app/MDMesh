// Whether the console can reach its server, as one shared answer fed by every REST request (api/client.ts), so a
// lost connection is said once instead of by every card. One failed request isn't enough: the server counts as
// unreachable after two failed attempts in a row, or one while the browser itself says it's offline. Requests that
// were already on their way when one failed are the same attempt, so a page whose ten requests fail together has
// failed once. Any answer from the server, an error too, means it's reachable (a proxy's 5xx or the recovery page
// isn't one). After a failure, a cheap public request checks again, soon after the first and then every few
// seconds, and at once when the browser comes back online; when one gets through after the server was lost,
// everything waiting for it retries once.
import { useEffect, useRef, useSyncExternalStore } from 'react';

const FIRST_CHECK_MS = 1000;
const PROBE_MS = 5000;

export interface ServerReach {
  reachable: boolean;
  /** When the last request got an answer (ms), null before the first. Updated as the server comes and goes. */
  lastAnswerAt: number | null;
  /** When the server answered again after it was lost (ms), null if it never was. */
  backAt: number | null;
}

// Changes only when the server is lost or back, so the many answers in between re-render nothing.
let state: ServerReach = { reachable: true, lastAnswerAt: null, backAt: null };
let lastAnswerAt: number | null = null;
let failures = 0;
// Counts failed attempts, never reset: a request that started before the last one counted is part of it.
let attempt = 0;
let probe: (() => Promise<unknown>) | null = null;
let probing = false;
let timer: ReturnType<typeof setTimeout> | undefined;
const listeners = new Set<() => void>();
const reconnectListeners = new Set<() => void>();

function set(next: ServerReach) {
  state = next;
  for (const l of listeners) l();
}

function scheduleProbe(ms: number) {
  clearTimeout(timer);
  timer = setTimeout(checkNow, ms);
}

function checkNow() {
  clearTimeout(timer);
  if (probing || !probe) return;
  probing = true;
  // The probe's own answer or failure is reported by the client like any request; a failure schedules the next one.
  void probe()
    .catch(() => undefined)
    .finally(() => {
      probing = false;
    });
}

/** The request the client makes to check again while the server is unreachable. */
export function setConnectionProbe(fn: () => Promise<unknown>): void {
  probe = fn;
}

/** Taken as a request starts, and given back with its failure. */
export function requestMark(): number {
  return attempt;
}

/** A request got an HTTP answer. */
export function reportAnswer(): void {
  failures = 0;
  lastAnswerAt = Date.now();
  if (state.reachable) return;
  clearTimeout(timer);
  set({ reachable: true, lastAnswerAt, backAt: lastAnswerAt });
  for (const l of reconnectListeners) l();
}

/** A request that started at `mark` (requestMark) got no answer from the server (not an abort). */
export function reportNetworkFailure(mark: number): void {
  if (mark !== attempt) return; // on its way before the last failure: the same attempt
  attempt++;
  failures++;
  const offline = typeof navigator !== 'undefined' && navigator.onLine === false;
  if (state.reachable && (failures >= 2 || offline)) set({ ...state, reachable: false, lastAnswerAt });
  scheduleProbe(state.reachable ? FIRST_CHECK_MS : PROBE_MS);
}

if (typeof window !== 'undefined') {
  window.addEventListener('online', () => {
    if (!state.reachable) checkNow();
  });
}

function subscribe(l: () => void) {
  listeners.add(l);
  return () => listeners.delete(l);
}

export function useServerReach(): ServerReach {
  return useSyncExternalStore(subscribe, () => state);
}

/** Runs `retry` once each time the server is reachable again after it wasn't. */
export function useOnReconnect(retry: (() => void) | undefined): void {
  const latest = useRef(retry);
  useEffect(() => {
    latest.current = retry;
  });
  useEffect(() => {
    const l = () => latest.current?.();
    reconnectListeners.add(l);
    return () => {
      reconnectListeners.delete(l);
    };
  }, []);
}

/** Tests only: back to a reachable server with no history. */
export function resetConnectionForTests(): void {
  clearTimeout(timer);
  failures = 0;
  attempt = 0;
  probing = false;
  lastAnswerAt = null;
  state = { reachable: true, lastAnswerAt: null, backAt: null };
}
