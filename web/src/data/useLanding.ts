// How a page that depends on the configuration check lands: in one piece once the check has settled, or after
// LANDING_WAIT_MS without it, whichever comes first. Without it, `late` stays true: the page has kept a place for the
// answers, and must not insert, remove or reorder anything above what is being read when they come.
import { useCallback, useEffect, useState } from 'react';
import type { SyncCheck } from './fleetHealth';

export const LANDING_WAIT_MS = 2000;

export interface Landing {
  /** The page shows its data (before: placeholders). */
  landed: boolean;
  /** It landed before the check had settled. */
  late: boolean;
  /** Lay the page out in full again, on the user's own action (a new filter) or with new data. */
  release: () => void;
}

export function useLanding(ready: boolean, check: SyncCheck): Landing {
  const [landed, setLanded] = useState(false);
  const [late, setLate] = useState(false);
  // Both set while rendering, so no frame shows the answers without the page, or the page without its kept place.
  if (!landed && ready && check !== 'pending') setLanded(true);
  if (landed && check === 'pending' && !late) setLate(true);
  useEffect(() => {
    if (landed || !ready || check !== 'pending') return;
    const t = window.setTimeout(() => setLanded(true), LANDING_WAIT_MS);
    return () => window.clearTimeout(t);
  }, [landed, ready, check]);
  const release = useCallback(() => setLate(false), []);
  return { landed, late, release };
}
