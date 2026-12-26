// How a page that depends on the configuration check lands the first time: in one piece once the check has settled, or
// after LANDING_WAIT_MS without it, whichever comes first. Without it, `late` stays true: the page has kept a place for
// the answers, and must not insert, remove or reorder anything above what is being read when they come.
import { useCallback, useEffect, useState } from 'react';
import type { SyncCheck } from './fleetHealth';

/** Enough for a server that answers in 400 ms (the summary, then the devices), so problems come first in one draw. */
export const LANDING_WAIT_MS = 1000;

export interface Landing {
  /** The page shows its data (before: placeholders). */
  landed: boolean;
  /** It landed before the check had settled. Never set by a later check: that one is over when its answers are in. */
  late: boolean;
  /** Lay the page out in full again, on the user's own action (a new filter). */
  release: () => void;
}

export function useLanding(ready: boolean, check: SyncCheck): Landing {
  // One value, set once: a wait that runs out as the answers are being drawn can't make the drawn page a late one.
  const [landing, setLanding] = useState<'full' | 'late' | null>(null);
  // Set while rendering, so no frame shows the answers without the page.
  if (!landing && ready && check !== 'pending') setLanding('full');
  useEffect(() => {
    if (landing || !ready || check !== 'pending') return;
    const t = window.setTimeout(() => setLanding((l) => l ?? 'late'), LANDING_WAIT_MS);
    return () => window.clearTimeout(t);
  }, [landing, ready, check]);
  const release = useCallback(() => setLanding((l) => l && 'full'), []);
  return { landed: landing !== null, late: landing === 'late', release };
}
