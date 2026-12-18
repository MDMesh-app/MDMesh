import { useState } from 'react';
import { useAuth } from '../auth/AuthContext';

// A list page's saved look (its sort, table or cards, page size), so it opens the way the user left it.
//
// - Where: localStorage, which the browser keeps per origin, so per server. The key holds the signed-in user's id, so
//   two people sharing a browser each get their own: `mdmesh-view:v1:<user id>:<page>`.
// - Version: the `v1` in the key. A change to what a page saves that old data can't fill bumps it, and the old keys
//   are then ignored.
// - Reading: each page checks what it reads field by field (`parse`) and keeps its default for anything missing or
//   wrong, so old, edited or broken data never breaks the page.
// - Precedence: a page's URL wins wherever it says something (`?view=cards`, so links keep working); the saved look
//   fills in what the URL leaves out.
// - Storage that is off or full: nothing is saved, and the choice lasts while the page stays open.

const VERSION = 1;

export const savedViewKey = (userId: number, page: string) => `mdmesh-view:v${VERSION}:${userId}:${page}`;

/** localStorage, or null when it holds nothing there or can't be read. */
export function readStorage(key: string): string | null {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

function readJson(key: string | null): unknown {
  const raw = key ? readStorage(key) : null;
  if (raw === null) return null;
  try {
    return JSON.parse(raw) as unknown;
  } catch {
    return null;
  }
}

/** A plain object's own field, or undefined. */
export function field(raw: unknown, name: string): unknown {
  return typeof raw === 'object' && raw !== null && !Array.isArray(raw) && Object.prototype.hasOwnProperty.call(raw, name)
    ? (raw as Record<string, unknown>)[name]
    : undefined;
}

/** Saves `value` under `key`; false when storage is off or full. */
function save(key: string, value: unknown): boolean {
  try {
    localStorage.setItem(key, JSON.stringify(value));
    return true;
  } catch {
    return false;
  }
}

/**
 * The page's saved look and a setter that merges a change into it and saves it. `parse` gets what was stored (null
 * when nothing was) and returns a whole, valid look. `oldKeys` are an older console's unscoped keys that `parse(null)`
 * reads: the first user with nothing saved takes them into their own key, and they are removed.
 *
 * The key is fixed for the page's life: ProtectedRoute mounts the pages afresh when another user signs in.
 */
export function useSavedView<T extends object>(
  page: string,
  parse: (raw: unknown) => T,
  oldKeys: readonly string[] = [],
): [T, (change: Partial<T>) => void] {
  const { user } = useAuth();
  const key = user ? savedViewKey(user.id, page) : null;
  const [value, setValue] = useState(() => {
    const stored = readJson(key);
    const look = parse(stored);
    if (key && stored === null && oldKeys.some((k) => readStorage(k) !== null) && save(key, look)) {
      for (const k of oldKeys) localStorage.removeItem(k);
    }
    return look;
  });
  const update = (change: Partial<T>) => {
    setValue((prev) => ({ ...prev, ...change }));
    // Into what is saved now, not this tab's copy: another tab's choice of another field stays. Storage off or full:
    // the choice lasts while the page is open.
    if (key) save(key, { ...parse(readJson(key)), ...change });
  };
  return [value, update];
}
