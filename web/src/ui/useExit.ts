import { useEffect, useState, type AnimationEvent } from 'react';
import { leavePage } from './focusPlace';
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

/**
 * Runs `then` once the overlays now closing have played their exit (Radix marks a closing dialog, menu or popover
 * `data-state="closed"` until its animation ends) and handed focus back, so a page change right after a dialog's
 * action doesn't cut the exit off, and a dialog that opens next (the leave question) sees where focus came from.
 * Skipped if the page changed meanwhile. Where nothing animates (reduced motion, tests) it doesn't wait.
 * `pageChange`: `then` changes the route, so focus those overlays hand back to the page isn't put back (ui/focusPlace's
 * leavePage): the next page would remove it, and the shell moves focus to that page. False where `then` may not leave
 * (a navigation the leave guard will hold): focus goes back as usual.
 */
export function afterExits(then: () => void, { pageChange = true }: { pageChange?: boolean } = {}) {
  if (typeof document.getAnimations !== 'function') {
    then();
    return;
  }
  const from = window.location.href;
  const release = pageChange ? leavePage() : () => undefined;
  let closing: Element[] = [];
  let done = false;
  const run = () => {
    if (done) return;
    done = true;
    if (window.location.href === from) then();
    release();
  };
  // Radix unmounts an overlay at its animation's end, then hands focus back a task later.
  const gone = () => {
    if (done) return;
    if (closing.some((el) => el.isConnected)) requestAnimationFrame(gone);
    else window.setTimeout(run, 0);
  };
  window.setTimeout(run, LEAVE_MS);
  // Two frames, so a close set after an await has rendered and its exit has started.
  requestAnimationFrame(() =>
    requestAnimationFrame(() => {
      closing = Array.from(document.querySelectorAll('[data-state="closed"]')).filter((el) => el.getAnimations().length);
      const exits = closing.flatMap((el) => el.getAnimations());
      void Promise.allSettled(exits.map((a) => a.finished)).then(gone);
    }),
  );
}
