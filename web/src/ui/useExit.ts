import { useEffect, useState, type AnimationEvent } from 'react';
import { MOTION_QUERY, useMediaQuery } from './useMediaQuery';

/** Something leaving is gone after this even if its animation never ends (a background tab). */
export const LEAVE_MS = 400;

/**
 * Keeps an element on the page while it plays its exit animation, then lets it go. `shown` turning false starts the
 * exit: render while `mounted`, with the exit animation while `leaving`, and pass `onAnimationEnd` to the element.
 * `entering` is true from `shown` turning true (not on the first render) until the element's enter animation ends.
 * Only where motion is welcome: with reduced motion it comes and goes at once.
 */
export function useExit(shown: boolean) {
  const motion = useMediaQuery(MOTION_QUERY);
  const [was, setWas] = useState(shown);
  const [leaving, setLeaving] = useState(false);
  const [entering, setEntering] = useState(false);
  if (was !== shown) {
    setWas(shown);
    setLeaving(!shown && motion);
    setEntering(shown && motion);
  }
  const moving = leaving || entering;
  useEffect(() => {
    if (!moving) return;
    const t = window.setTimeout(() => {
      setLeaving(false);
      setEntering(false);
    }, LEAVE_MS);
    return () => window.clearTimeout(t);
  }, [moving, shown]);
  const onAnimationEnd = (e: AnimationEvent) => {
    if (e.target !== e.currentTarget) return;
    setLeaving(false);
    setEntering(false);
  };
  return { mounted: shown || leaving, leaving, entering, onAnimationEnd };
}
