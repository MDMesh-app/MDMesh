import { useEffect, useLayoutEffect, useRef, type RefObject } from 'react';

/**
 * Marks a horizontally scrolling strip (tabs, a segmented filter, a section nav on phones) with `data-overflow`:
 * `start`, `end`, `both` or nothing, by which of its ends has more beyond it. Its CSS fades only those edges, so a
 * strip that fits shows no fade and one scrolled to its end no longer fades there.
 */
export function useOverflowFade(ref: RefObject<HTMLElement | null>) {
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el) return;
    const update = () => {
      const max = el.scrollWidth - el.clientWidth;
      const start = el.scrollLeft > 1;
      const end = max - el.scrollLeft > 1;
      const v = start && end ? 'both' : start ? 'start' : end ? 'end' : '';
      if (v) el.setAttribute('data-overflow', v);
      else el.removeAttribute('data-overflow');
    };
    update();
    el.addEventListener('scroll', update, { passive: true });
    const ro = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(update);
    ro?.observe(el);
    return () => {
      el.removeEventListener('scroll', update);
      ro?.disconnect();
    };
  }, [ref]);
}

/** The edge fades' width (`--fade-*` in tokens.css: `--space-8`). The current item is placed clear of them. */
const FADE = 32;

/**
 * Scrolls a sideways strip so its current item (`selector`: the selected tab or option, the current section) is in
 * view and clear of the edge fades. On a phone, a later tab opened by its URL or a selected option past the edge would
 * otherwise sit hidden under the fade. It runs when the current item changes, and after a render that moved it (a
 * count arriving in a tab before it) unless someone has scrolled the strip by hand since. Left-to-right strips only,
 * as useOverflowFade.
 */
export function useKeepCurrentInView(ref: RefObject<HTMLElement | null>, selector: string) {
  const shown = useRef<Element | null>(null);
  const placed = useRef(0);
  useEffect(() => {
    const strip = ref.current;
    if (!strip) return;
    const item = strip.querySelector<HTMLElement>(selector);
    if (item === shown.current && strip.scrollLeft !== placed.current) return;
    shown.current = item;
    const at = strip.scrollLeft;
    const width = strip.clientWidth;
    const max = strip.scrollWidth - width;
    if (item && max > 0) {
      const left = item.getBoundingClientRect().left - strip.getBoundingClientRect().left + at;
      const right = left + item.offsetWidth;
      // An end has a fade while there is more beyond it (useOverflowFade's rule).
      const from = at > 1 ? at + FADE : at;
      const to = max - at > 1 ? at + width - FADE : at + width;
      // A third of the way in, whole and clear of both fades (an item too wide for that shows its start).
      const target = Math.max(0, Math.min(max, left - FADE, Math.max(right + FADE - width, left - width / 3)));
      if ((left < from || right > to) && Math.abs(target - at) > 1) strip.scrollTo({ left: target });
    }
    placed.current = strip.scrollLeft;
  });
}
