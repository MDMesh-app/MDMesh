import { useEffect, useLayoutEffect, useRef, type MutableRefObject, type RefObject } from 'react';

/**
 * Observes the strip's items with `ro` as renders add them, and lets go of them once removed. An item can widen while
 * the strip keeps its size (a count arriving in it, a font loading), so watching the strip alone misses it.
 */
function watchItems(strip: HTMLElement | null, ro: ResizeObserver | null, watched: MutableRefObject<Set<Element>>) {
  if (!strip || !ro) return;
  const items = new Set(Array.from(strip.children));
  for (const el of watched.current) if (!items.has(el)) ro.unobserve(el);
  for (const el of items) if (!watched.current.has(el)) ro.observe(el);
  watched.current = items;
}

/**
 * Marks a horizontally scrolling strip (tabs, a segmented filter, a section nav on phones) with `data-overflow`:
 * `start`, `end`, `both` or nothing, by which of its ends has more beyond it. Its CSS fades only those edges, so a
 * strip that fits shows no fade and one scrolled to its end no longer fades there. A strip that only scrolls once
 * marked (Segmented on phones) works too: scrollWidth counts what overflows either way.
 */
export function useOverflowFade(ref: RefObject<HTMLElement | null>) {
  const ro = useRef<ResizeObserver | null>(null);
  const watched = useRef(new Set<Element>());
  const sync = useRef(() => {});
  // After each render: it may have added, removed or widened an item.
  useLayoutEffect(() => {
    watchItems(ref.current, ro.current, watched);
    sync.current();
  });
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
    sync.current = update;
    update();
    el.addEventListener('scroll', update, { passive: true });
    if (typeof ResizeObserver !== 'undefined') {
      ro.current = new ResizeObserver(update);
      ro.current.observe(el);
      watchItems(el, ro.current, watched);
    }
    return () => {
      el.removeEventListener('scroll', update);
      ro.current?.disconnect();
      ro.current = null;
      watched.current = new Set();
      sync.current = () => {};
    };
  }, [ref]);
}

/** The edge fades' width: `--fade-*` in tokens.css fade over `--space-8`. */
function fadeWidth(strip: HTMLElement) {
  return parseFloat(getComputedStyle(strip).getPropertyValue('--space-8')) || 0;
}

/**
 * How much of the item at [left, right] the strip shows clear of its fades when scrolled to `at`. An end fades while
 * more than 1px lies beyond it (useOverflowFade's rule).
 */
function clearPart(at: number, left: number, right: number, width: number, max: number, fade: number) {
  const from = at > 1 ? at + fade : at;
  const to = max - at > 1 ? at + width - fade : at + width;
  return Math.max(0, Math.min(right, to) - Math.max(left, from));
}

/**
 * Where to scroll a strip `width` wide (scrolling up to `max`) to show the item at [left, right]: whole and clear of
 * both fades, about a third of the way in; or, when no position shows it whole (a long label in a narrow strip), the
 * position that shows most of it, its start first.
 */
function placement(left: number, right: number, width: number, max: number, fade: number) {
  const clear = (at: number) => clearPart(at, left, right, width, max, fade);
  const third = Math.min(left - fade, Math.max(right + fade - width, left - width / 3));
  // The browser keeps whole pixels of scroll: try both sides of each position. 1 and max - 1 are the furthest an end
  // can be scrolled while its fade is still off.
  const tries = [third, left - fade, right + fade - width, 0, 1, max - 1, max].flatMap((t) => [
    Math.floor(t),
    Math.ceil(t),
  ]);
  let best = Math.max(0, Math.min(max, tries[0]));
  for (const at of tries.map((t) => Math.max(0, Math.min(max, t)))) if (clear(at) > clear(best) + 0.01) best = at;
  return { at: best, clear };
}

/**
 * Scrolls a sideways strip so its current item (`selector`: the selected tab or option, the current section) is in
 * view and clear of the edge fades. On a phone, a later tab opened by its URL or a selected option past the edge would
 * otherwise sit hidden under the fade. It runs when the current item changes, after a render that moved it (a count
 * arriving in a tab before it) and when the strip or its items are resized, unless someone has scrolled the strip by
 * hand since the item became current. Left-to-right strips only, as useOverflowFade.
 */
export function useKeepCurrentInView(ref: RefObject<HTMLElement | null>, selector: string) {
  const shown = useRef<Element | null>(null);
  const byHand = useRef(false);
  const place = useRef(() => {});
  place.current = () => {
    const strip = ref.current;
    if (!strip) return;
    const item = strip.querySelector<HTMLElement>(selector);
    if (item !== shown.current) {
      shown.current = item;
      byHand.current = false;
    }
    const at = strip.scrollLeft;
    const width = strip.clientWidth;
    const max = strip.scrollWidth - width;
    if (!item || byHand.current || max <= 0) return;
    // In the strip's scrolling coordinates, which start inside its border.
    const left = item.getBoundingClientRect().left - strip.getBoundingClientRect().left - strip.clientLeft + at;
    const target = placement(left, left + item.offsetWidth, width, max, fadeWidth(strip));
    if (target.clear(target.at) > target.clear(at) + 0.5) strip.scrollTo({ left: target.at });
  };
  // The strip's items, observed as renders add them (a font loading widens them), and let go of once removed.
  const ro = useRef<ResizeObserver | null>(null);
  const watched = useRef(new Set<Element>());
  const watch = () => watchItems(ref.current, ro.current, watched);
  // In the commit that moved or resized the item, before the page can paint it unplaced.
  useLayoutEffect(() => {
    watch();
    place.current();
  });
  useEffect(() => {
    const strip = ref.current;
    if (!strip) return;
    // Someone scrolling the strip sideways by hand: it stays where they put it. A mostly vertical wheel or swipe over
    // it (a trackpad drifts a little sideways) scrolls the page, not the strip. Browsers report shift+wheel as
    // sideways; some only set shiftKey.
    const wheel = (e: WheelEvent) => {
      if (Math.abs(e.deltaX) > Math.abs(e.deltaY) || e.shiftKey) byHand.current = true;
    };
    let touch: { x: number; y: number } | null = null;
    const touchStart = (e: TouchEvent) => {
      touch = e.touches.length === 1 ? { x: e.touches[0].clientX, y: e.touches[0].clientY } : null;
    };
    const touchMove = (e: TouchEvent) => {
      const t = e.touches[0];
      if (touch && t && Math.abs(t.clientX - touch.x) > Math.abs(t.clientY - touch.y)) byHand.current = true;
    };
    strip.addEventListener('wheel', wheel, { passive: true });
    strip.addEventListener('touchstart', touchStart, { passive: true });
    strip.addEventListener('touchmove', touchMove, { passive: true });
    if (typeof ResizeObserver !== 'undefined') {
      ro.current = new ResizeObserver(() => place.current());
      ro.current.observe(strip);
      watch();
    }
    return () => {
      strip.removeEventListener('wheel', wheel);
      strip.removeEventListener('touchstart', touchStart);
      strip.removeEventListener('touchmove', touchMove);
      ro.current?.disconnect();
      ro.current = null;
      watched.current = new Set();
    };
  }, [ref]);
}
