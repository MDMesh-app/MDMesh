import { useEffect, useState, type AnimationEvent } from 'react';
import { MOTION_QUERY, useMediaQuery } from './useMediaQuery';

/** Something leaving is gone after this even if its animation never ends (a background tab). */
export const LEAVE_MS = 400;

/**
 * Keeps an element on the page while it plays its exit animation, then lets it go. `shown` turning false starts the
 * exit: render while `mounted`, with the exit animation while `leaving`, and pass `onAnimationEnd` to the element.
 * Only where motion is welcome: with reduced motion it goes at once.
 */
export function useExit(shown: boolean) {
  const motion = useMediaQuery(MOTION_QUERY);
  const [was, setWas] = useState(shown);
  const [leaving, setLeaving] = useState(false);
  if (was !== shown) {
    setWas(shown);
    setLeaving(!shown && motion);
  }
  useEffect(() => {
    if (!leaving) return;
    const t = window.setTimeout(() => setLeaving(false), LEAVE_MS);
    return () => window.clearTimeout(t);
  }, [leaving]);
  const onAnimationEnd = (e: AnimationEvent) => {
    if (leaving && e.target === e.currentTarget) setLeaving(false);
  };
  return { mounted: shown || leaving, leaving, onAnimationEnd };
}
