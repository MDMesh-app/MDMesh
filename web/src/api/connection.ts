// Whether the console can reach its server, as one shared answer fed by every REST request (api/client.ts), so a
// lost connection is said once instead of by every card. One failed request isn't enough: the server counts as
// unreachable after two network failures in a row, or one while the browser itself says it's offline. Any answer
// from the server, an error too, means it's reachable (a proxy's 502 to 504 or the recovery page isn't one). After a
// failure, a cheap public request checks again every few seconds, and at once when the browser comes back online;
// when one gets through after the server was lost, everything waiting for it retries once.
import { useEffect, useRef, useSyncExternalStore } from 'react';

const PROBE_MS = 5000;

export interface ServerReach {
  reachable: boolean;
  /** When the last request got an answer (ms), null before the first. */
  lastAnswerAt: number | null;
}

let state: ServerReach = { reachable: true, lastAnswerAt: null };
let failures = 0;
let probe: (() => Promise<unknown>) | null = null;
let timer: ReturnType<typeof setTimeout> | undefined;
const listeners = new Set<() => void>();
const reconnectListeners = new Set<() => void>();

function set(next: ServerReach) {
  state = next;
  for (const l of listeners) l();
}

function scheduleProbe() {
  clearTimeout(timer);
  timer = setTimeout(checkNow, PROBE_MS);
}

let probing = false;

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

/** A request got an HTTP answer. */
export function reportAnswer(): void {
  failures = 0;
  const wasDown = !state.reachable;
  set({ reachable: true, lastAnswerAt: Date.now() });
  if (!wasDown) return;
  clearTimeout(timer);
  for (const l of reconnectListeners) l();
}

/** A request got no answer at all (not an abort). */
export function reportNetworkFailure(): void {
  failures++;
  const offline = typeof navigator !== 'undefined' && navigator.onLine === false;
  if (state.reachable && (failures >= 2 || offline)) set({ ...state, reachable: false });
  scheduleProbe();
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
  probing = false;
  state = { reachable: true, lastAnswerAt: null };
}
