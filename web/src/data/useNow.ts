import { useEffect, useState } from 'react';

/** The time, renewed every `ms` while `enabled` is true, so presence and relative times decay while open. */
export function useNow(ms = 30_000, enabled = true): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!enabled) return;
    setNow(Date.now());
    const t = setInterval(() => setNow(Date.now()), ms);
    return () => clearInterval(t);
  }, [ms, enabled]);
  return now;
}
