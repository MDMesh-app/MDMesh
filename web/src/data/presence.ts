// Device presence: online when its last check-in is recent.

/**
 * Online if the last check-in is within this window (ms): offline after 30 minutes with nothing, about three
 * heartbeats. The agent checks in on a 10-minute heartbeat, which Doze can hold back, with a 15-minute WorkManager
 * check-in as the fallback, so a healthy device doesn't flicker offline (#185).
 */
export const ONLINE_WINDOW_MS = 30 * 60 * 1000;

export function isOnline(lastUpdate?: number, now: number = Date.now()): boolean {
  if (!lastUpdate) return false;
  return now - lastUpdate <= ONLINE_WINDOW_MS;
}

/**
 * The warn toast after a wake (forceSync) that found no live connection, in the same words on every page: the sync,
 * or the command just queued, waits for the device's next check-in. A device can look online and still have none.
 */
export function notConnected(number: string, after: 'sync' | 'command'): [title: string, body: string] {
  return [
    `${number} isn’t connected right now`,
    after === 'sync' ? 'It syncs at its next check-in.' : 'It gets the command at its next check-in.',
  ];
}
