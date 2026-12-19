import { useEffect, useState } from 'react';

/** How long a part may keep its place for a slower answer before it shows what it has. */
export const HOLD_MS = 2000;

/**
 * True while `waiting`, for HOLD_MS at most: a part that lands once holds its place briefly, but an answer that hangs
 * never hides what is already in. Once the hold has run out it stays out, so a later wait (a reload) doesn't hold again.
 */
export function useHold(waiting: boolean): boolean {
  const [expired, setExpired] = useState(false);
  useEffect(() => {
    if (!waiting || expired) return;
    const t = window.setTimeout(() => setExpired(true), HOLD_MS);
    return () => window.clearTimeout(t);
  }, [waiting, expired]);
  return waiting && !expired;
}
