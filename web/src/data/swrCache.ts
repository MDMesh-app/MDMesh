/**
 * Lightweight in-memory Stale-While-Revalidate (SWR) cache for console navigation.
 * Pages hydrate immediately from warm cache on revisit (0ms skeleton flash) while still
 * silently revalidating against the server in the background.
 * Cleared whenever the signed-in user changes or signs out.
 */

interface CacheEntry<T> {
  value: T;
  at: number;
}

const DEFAULT_MAX_AGE_MS = 5 * 60_000;
const store = new Map<string, CacheEntry<unknown>>();

export function getSwr<T>(key: string, maxAgeMs = DEFAULT_MAX_AGE_MS): T | undefined {
  const hit = store.get(key);
  if (!hit) return undefined;
  if (Date.now() - hit.at > maxAgeMs) {
    store.delete(key);
    return undefined;
  }
  return hit.value as T;
}

export function setSwr<T>(key: string, value: T): void {
  store.set(key, { value, at: Date.now() });
}

export function clearSwr(prefix?: string): void {
  if (!prefix) {
    store.clear();
    return;
  }
  for (const key of store.keys()) {
    if (key.startsWith(prefix)) store.delete(key);
  }
}
