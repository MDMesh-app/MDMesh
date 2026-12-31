import { Fragment, useEffect, useLayoutEffect, useMemo, useRef, useState, type CSSProperties, type MouseEvent, type ReactNode } from 'react';
import { useLocation } from 'react-router';
import { cx } from './cx';
import { isProgrammaticScroll, revealAndFocus } from './scrollToProblem';
import { useKeepCurrentInView, useOverflowFade } from './useOverflowFade';
import './SectionNav.css';

export interface SectionNavSubItem {
  /** Id of the sub-section element the link scrolls to. */
  id: string;
  label: ReactNode;
  /** Right-aligned compact meta (e.g. an enforced count). */
  meta?: ReactNode;
  metaTone?: 'default' | 'ok' | 'warn' | 'alert';
}

export interface SectionNavItem {
  /** Id of the section element the link scrolls to. */
  id: string;
  label: ReactNode;
  /** Right-aligned 12px meta: a count ("3"), "2 changed", "1 ready", "Running". */
  meta?: ReactNode;
  metaTone?: 'default' | 'ok' | 'warn' | 'alert';
  /** Optional nested sub-anchors shown beneath the active section on desktop rails. */
  children?: ReadonlyArray<SectionNavSubItem>;
}

export interface SectionNavProps {
  items: ReadonlyArray<SectionNavItem>;
  'aria-label': string;
  /** Controlled active id; omit to let the built-in scroll-spy track the section in view. */
  activeId?: string;
  /** Distance from the viewport top at which a section counts as current (px). */
  spyOffset?: number;
  className?: string;
}

/**
 * Tracks which section's top has passed `offset`; near the end of a scrolling page the threshold sweeps smoothly down
 * to the viewport bottom so short tail sections activate progressively instead of skipping and teleporting on the last
 * 2px. A page too short to scroll never jumps to the final section.
 */
// eslint-disable-next-line react-refresh/only-export-components
export function useScrollSpy(ids: ReadonlyArray<string>, offset = 120): string | undefined {
  const [active, setActive] = useState<string | undefined>(ids[0]);
  const key = ids.join('|');
  useEffect(() => {
    let frame = 0;
    const update = () => {
      frame = 0;
      const doc = document.documentElement;
      const maxScrollY = Math.max(0, doc.scrollHeight - window.innerHeight);
      const scrolls = maxScrollY > 2;
      let effectiveOffset = offset;
      if (scrolls && window.scrollY > 0) {
        const remaining = Math.max(0, maxScrollY - window.scrollY);
        const rampSpan = Math.min(Math.max(0, window.innerHeight - offset), maxScrollY);
        if (rampSpan > 0 && remaining < rampSpan) {
          const progress = (rampSpan - remaining) / rampSpan;
          effectiveOffset = offset + progress * Math.max(0, window.innerHeight - offset);
        }
      }
      let current = ids[0];
      for (const id of ids) {
        const el = document.getElementById(id);
        if (el && el.getBoundingClientRect().top - effectiveOffset <= 0) current = id;
      }
      if (scrolls && window.scrollY > 0 && window.innerHeight + window.scrollY >= doc.scrollHeight - 2 && ids.length) {
        current = ids[ids.length - 1];
      }
      setActive(current);
    };
    const onScroll = () => {
      if (!frame) frame = requestAnimationFrame(update);
    };
    update();
    window.addEventListener('scroll', onScroll, { passive: true });
    window.addEventListener('resize', onScroll);
    return () => {
      window.removeEventListener('scroll', onScroll);
      window.removeEventListener('resize', onScroll);
      if (frame) cancelAnimationFrame(frame);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key, offset]);
  return active;
}

/** Keys that scroll the page by hand (they end a pin). */
const SCROLL_KEYS = ['ArrowUp', 'ArrowDown', 'PageUp', 'PageDown', 'Home', 'End', ' '];
/** Silence after the last scroll event that marks a programmatic jump as settled (ms). */
const SETTLE_IDLE_MS = 160;
/** Post-settle scroll movement (px) that releases a pinned section (scrollbar drag, autoscroll, etc.). */
const UNPIN_SCROLL_PX = 8;

interface PinnedTarget {
  id: string;
  parentId?: string;
}

/**
 * The section the user jumped to (a side-nav click, or a link to the page's #section) stays current until they
 * scroll by hand — via wheel, touch, keys, scrollbar drag, or any scroll after the jump settles.
 * Each router location's #section is applied at most once, so later changes to `ids` cannot override a newer choice.
 */
function usePinnedSection(
  ids: ReadonlyArray<string>,
  parentById: ReadonlyMap<string, string>,
): [PinnedTarget | null, (next: PinnedTarget | null) => void, (next: PinnedTarget) => void] {
  const { hash, key } = useLocation();
  const [pinned, setPinned] = useState<PinnedTarget | null>(null);
  const idsKey = ids.join('|');
  const location = `${key}${hash}`;
  // The location whose #section has been applied, or overtaken by the user's own jump.
  const consumed = useRef<string | null>(null);
  useEffect(() => {
    if (consumed.current === location) return;
    const id = decodeURIComponent(hash.replace(/^#/, ''));
    // A target that is not listed yet stays pending, and resolves when it first appears.
    if (!id || !ids.includes(id)) return;
    consumed.current = location;
    setPinned({ id, parentId: parentById.get(id) });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [location, idsKey]);
  useEffect(() => {
    if (!pinned) return;
    let settled = false;
    let settledY = window.scrollY;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const markSettled = () => {
      clearTimeout(timer);
      settled = true;
      settledY = window.scrollY;
    };
    // Programmatic smooth scroll finishes with scrollend or a brief silence; if no scroll happens at all, settle fast.
    timer = setTimeout(markSettled, SETTLE_IDLE_MS);
    const clear = () => setPinned(null);
    const onKey = (e: KeyboardEvent) => {
      if (SCROLL_KEYS.includes(e.key)) clear();
    };
    const onPointerDown = (e: PointerEvent) => {
      if (e.clientX >= document.documentElement.clientWidth) clear();
    };
    const onScroll = () => {
      if (isProgrammaticScroll() || !settled) {
        settled = false;
        settledY = window.scrollY;
        clearTimeout(timer);
        timer = setTimeout(markSettled, SETTLE_IDLE_MS);
        return;
      }
      if (Math.abs(window.scrollY - settledY) > UNPIN_SCROLL_PX) clear();
    };
    window.addEventListener('wheel', clear, { passive: true });
    window.addEventListener('touchmove', clear, { passive: true });
    window.addEventListener('keydown', onKey);
    window.addEventListener('pointerdown', onPointerDown, { passive: true });
    window.addEventListener('scroll', onScroll, { passive: true });
    window.addEventListener('scrollend', markSettled, { passive: true });
    return () => {
      clearTimeout(timer);
      window.removeEventListener('wheel', clear);
      window.removeEventListener('touchmove', clear);
      window.removeEventListener('keydown', onKey);
      window.removeEventListener('pointerdown', onPointerDown);
      window.removeEventListener('scroll', onScroll);
      window.removeEventListener('scrollend', markSettled);
    };
  }, [pinned]);
  const jump = (next: PinnedTarget) => {
    consumed.current = location;
    setPinned(next);
  };
  return [pinned, setPinned, jump];
}

/**
 * Section side-nav (configuration editor): a quiet rail, the current item marked by an ink bar on its left
 * edge, ink text at 500 and `aria-current="location"`. Real `href="#id"` anchors. Narrow screens: a scrollable line
 * menu, the current item underlined.
 * The current item follows the scroll position, except that a section jumped to stays current until the user
 * scrolls by hand.
 */
export function SectionNav({ items, activeId, spyOffset, className, ...aria }: SectionNavProps) {
  const { allIds, allIdSet, topIdSet, parentById } = useMemo(() => {
    const idsList: string[] = [];
    const topSet = new Set<string>();
    const parents = new Map<string, string>();
    for (const it of items) {
      idsList.push(it.id);
      topSet.add(it.id);
      if (it.children) {
        for (const sub of it.children) {
          idsList.push(sub.id);
          parents.set(sub.id, it.id);
        }
      }
    }
    return { allIds: idsList, allIdSet: new Set(idsList), topIdSet: topSet, parentById: parents };
  }, [items]);

  const spied = useScrollSpy(allIds, spyOffset);
  const [pinned, setPinned, jump] = usePinnedSection(allIds, parentById);

  // If a pinned child (e.g. a folded kiosk band) disappears from `items`, clear the stale pin and fall back cleanly
  // to its parent section (or to the scroll-spied / first visible section) so `aria-current` is never orphaned.
  const validPinned = pinned
    ? allIdSet.has(pinned.id)
      ? pinned.id
      : pinned.parentId && topIdSet.has(pinned.parentId)
        ? pinned.parentId
        : undefined
    : undefined;

  useEffect(() => {
    if (!pinned || allIdSet.has(pinned.id)) return;
    if (pinned.parentId && topIdSet.has(pinned.parentId)) {
      setPinned({ id: pinned.parentId });
    } else {
      setPinned(null);
    }
  }, [pinned, allIdSet, topIdSet, setPinned]);

  const validActiveProp = activeId && allIdSet.has(activeId) ? activeId : undefined;
  const validSpied = spied && allIdSet.has(spied) ? spied : undefined;
  const activeRaw = (activeId !== undefined ? validActiveProp : validPinned ?? validSpied) ?? items[0]?.id;
  const resolvedTop = activeRaw ? (parentById.get(activeRaw) ?? activeRaw) : undefined;
  const activeTop = resolvedTop && topIdSet.has(resolvedTop) ? resolvedTop : items[0]?.id;

  const go = (e: MouseEvent<HTMLAnchorElement>, id: string) => {
    const el = document.getElementById(id);
    if (!el) return;
    e.preventDefault();
    jump({ id, parentId: parentById.get(id) });
    history.replaceState(history.state, '', `#${id}`);
    // Move focus to the section so keyboard users continue from there.
    if (!el.hasAttribute('tabindex')) el.setAttribute('tabindex', '-1');
    revealAndFocus(el, 'start');
  };

  // Phones (a row that scrolls sideways): keep the current section's item in view as the page scrolls.
  const navRef = useRef<HTMLElement>(null);
  useOverflowFade(navRef);
  useKeepCurrentInView(navRef, '.is-current');

  // Gliding ink indicator: vertical bar on the desktop rail, horizontal underline on narrow screens.
  const placeIndicator = useRef<() => void>(() => {});
  useLayoutEffect(() => {
    const el = navRef.current;
    if (!el) return;
    let frame = 0;
    placeIndicator.current = () => {
      const on = el.querySelector<HTMLElement>('.v2-secnav__item.is-current');
      if (!on) {
        el.removeAttribute('data-indicator');
        return;
      }
      const style = getComputedStyle(on);
      const padL = parseFloat(style.paddingLeft) || 0;
      const padR = parseFloat(style.paddingRight) || 0;
      el.style.setProperty('--sec-y', `${on.offsetTop}px`);
      el.style.setProperty('--sec-h', `${on.offsetHeight}px`);
      el.style.setProperty('--sec-x', `${on.offsetLeft + padL}px`);
      el.style.setProperty('--sec-w', `${Math.max(0, on.offsetWidth - padL - padR)}px`);
      if (!el.hasAttribute('data-indicator')) {
        el.setAttribute('data-indicator', 'placed');
        frame = requestAnimationFrame(() => el.setAttribute('data-indicator', 'ready'));
      }
    };
    const ro = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(() => placeIndicator.current());
    ro?.observe(el);
    return () => {
      ro?.disconnect();
      cancelAnimationFrame(frame);
    };
  }, []);
  useLayoutEffect(() => placeIndicator.current());

  return (
    <nav ref={navRef} className={cx('v2-secnav', className)} {...aria}>
      {items.map((it) => {
        const on = it.id === activeTop;
        const subItems = it.children && it.children.length > 0 ? it.children : null;
        const activeSub = on && subItems
          ? (subItems.some((sub) => sub.id === activeRaw) ? activeRaw : subItems[0].id)
          : undefined;
        return (
          <Fragment key={it.id}>
            <a
              href={`#${it.id}`}
              aria-current={on ? 'location' : undefined}
              className={cx('v2-secnav__item', on && 'is-current')}
              onClick={(e) => go(e, it.id)}
            >
              <span className="v2-secnav__label">{it.label}</span>
              {it.meta !== undefined && it.meta !== null && it.meta !== '' ? (
                <span className={cx('v2-secnav__meta', it.metaTone && it.metaTone !== 'default' && `is-${it.metaTone}`)}>
                  {it.meta}
                </span>
              ) : null}
            </a>
            {on && subItems ? (
              <div className="v2-secnav__sub">
                {subItems.map((sub) => {
                  const subOn = sub.id === activeSub;
                  return (
                    <a
                      key={sub.id}
                      href={`#${sub.id}`}
                      aria-current={subOn ? 'location' : undefined}
                      className={cx('v2-secnav__subitem', subOn && 'is-active')}
                      onClick={(e) => go(e, sub.id)}
                    >
                      <span className="v2-secnav__sublabel">{sub.label}</span>
                      {sub.meta !== undefined && sub.meta !== null && sub.meta !== '' ? (
                        <span
                          className={cx(
                            'v2-secnav__submeta',
                            sub.metaTone && sub.metaTone !== 'default' && `is-${sub.metaTone}`,
                          )}
                        >
                          {sub.meta}
                        </span>
                      ) : null}
                    </a>
                  );
                })}
              </div>
            ) : null}
          </Fragment>
        );
      })}
    </nav>
  );
}

/**
 * Two-column layout for SectionNav pages: a 160px rail on the side nav's edge beside the content; under 900px, a line
 * menu over it.
 * `contentMax` caps the content column (px); a page may instead cap it from its CSS (Settings: --prose-max).
 * Above 900px the columns never wrap: the content takes what the rail leaves.
 */
export function SectionLayout({
  nav,
  children,
  contentMax,
  className,
}: {
  nav: ReactNode;
  children: ReactNode;
  contentMax?: number;
  /** @deprecated Has no effect: the columns no longer wrap on a wide screen. Kept so callers that pass it compile. */
  contentBasis?: number;
  className?: string;
}) {
  const style = { '--v2-sec-max': contentMax ? `${contentMax}px` : 'none' } as CSSProperties;
  return (
    <div className={cx('v2-seclayout', className)} style={style}>
      <div className="v2-seclayout__nav">{nav}</div>
      <div className="v2-seclayout__content">{children}</div>
    </div>
  );
}
