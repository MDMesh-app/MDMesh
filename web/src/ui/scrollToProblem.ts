import { FOCUSABLE } from './focusPlace';

let programmaticScrollAt = 0;
let programmaticScrollUntil = 0;

/** Mark a programmatic jump or hash-target re-scroll so scroll-spy pin listeners don't treat it as user scrolling. */
export function markProgrammaticScroll(durationMs = 240) {
  const now = performance.now();
  const until = now + durationMs;
  if (now >= programmaticScrollAt && now < programmaticScrollUntil) {
    programmaticScrollUntil = Math.max(programmaticScrollUntil, until);
  } else {
    programmaticScrollAt = now;
    programmaticScrollUntil = until;
  }
}

/** Whether a recent programmatic jump or hash-target layout re-scroll is still settling. */
export function isProgrammaticScroll(): boolean {
  const now = performance.now();
  return now >= programmaticScrollAt && now < programmaticScrollUntil;
}

/**
 * Bring `el` into view, gliding unless the user asked for reduced motion, then focus `target` (default `el`) where it
 * now stands, so the focus doesn't jump the page a second time. `block: 'start'` for a section jumped to by name.
 */
export function revealAndFocus(el: HTMLElement, block: ScrollLogicalPosition, target: HTMLElement = el) {
  const reduce = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
  markProgrammaticScroll();
  el.scrollIntoView?.({ block, behavior: reduce ? 'auto' : 'smooth' });
  target.focus({ preventScroll: true });
}

/**
 * Take the user to what stopped a save: the field itself, or a section's first field, centred so the sticky save bar
 * doesn't cover it, with the cursor in it. The field's own invalid ring marks it.
 */
export function scrollToProblem(el: HTMLElement | null | undefined) {
  if (!el) return;
  // A field in a disabled fieldset has no `disabled` of its own, and can't take the focus either.
  const inside = () => [...el.querySelectorAll<HTMLElement>(FOCUSABLE)].find((x) => !x.matches(':disabled'));
  const field = el.matches(FOCUSABLE) ? el : (inside() ?? el);
  revealAndFocus(field, 'center');
}
