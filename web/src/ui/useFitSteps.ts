import { useCallback, useLayoutEffect, useRef, useState } from 'react';

/**
 * How many steps a box's content takes to fit the box, by measure. Each step draws the content narrower (a table
 * column left out, the icons dropped from a tab row), up to `max`. Attach the returned ref to the box.
 *
 * `overflow(box)` says how many px the content, as drawn now, is wider than the box: 0 or less when it fits, null
 * when nothing is drawn to measure (cards in place of a table). While it overflows, the next step is taken. A step
 * is taken back only once the box is as wide as the content needed at the step before, so the two never flip back
 * and forth. Checks run when the box resizes, when a web font loads, and after every render (new rows or labels can
 * widen the content without resizing the box), before paint.
 */
export function useFitSteps(max: number, overflow: (box: HTMLElement) => number | null): [(el: HTMLElement | null) => void, number] {
  const [box, setBox] = useState<HTMLElement | null>(null);
  const [steps, setSteps] = useState(0);
  /** need[i]: the box's width the content needed at step i, when it last overflowed there. */
  const need = useRef<number[]>([]);
  const measure = useRef(overflow);
  measure.current = overflow;
  const update = useCallback(() => {
    if (!box) return;
    const over = measure.current(box);
    if (over !== null && over > 1) {
      if (steps >= max) return;
      need.current[steps] = box.clientWidth + over;
      setSteps(steps + 1);
    } else if (steps > 0 && box.clientWidth >= (need.current[steps - 1] ?? 0)) setSteps(steps - 1);
  }, [box, steps, max]);
  useLayoutEffect(() => {
    if (!box || typeof ResizeObserver === 'undefined') return;
    const ro = new ResizeObserver(update);
    ro.observe(box);
    // A web font that loads widens the content, not the box, so no resize says so (as in Segmented).
    const fonts = document.fonts as FontFaceSet | undefined;
    fonts?.addEventListener?.('loadingdone', update);
    return () => {
      ro.disconnect();
      fonts?.removeEventListener?.('loadingdone', update);
    };
  }, [box, update]);
  useLayoutEffect(update);
  return [setBox, Math.min(steps, max)];
}
