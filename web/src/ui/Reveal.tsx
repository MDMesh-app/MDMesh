import { useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { cx } from './cx';
import { focusPlace, placeOf, type FocusPlace } from './focusPlace';
import { useExit } from './useExit';
import './Reveal.css';

/**
 * A part of the page that opens in place, so what is below glides down instead of jumping: its grid row grows from
 * 0fr to 1fr in --dur-expand and folds back in --dur-enter. Reduced motion makes both instant (tokens.css). The
 * content stays mounted while closed, so what was typed in it is kept, and it is `inert` and `aria-hidden` then: no
 * Tab stop, nothing read out, and no part of a description it sits in. `as="span"` for one inside a line of text (a
 * setting's help).
 */
export function Reveal({
  open,
  id,
  as: Tag = 'div',
  className,
  children,
}: {
  open: boolean;
  /** For the opener's `aria-controls`. */
  id?: string;
  as?: 'div' | 'span';
  className?: string;
  children: ReactNode;
}) {
  return (
    <Tag id={id} className={cx('v2-reveal', open && 'is-open', className)} inert={!open} aria-hidden={open ? undefined : true}>
      <Tag className="v2-reveal__in">{children}</Tag>
    </Tag>
  );
}

/**
 * Something that comes and goes from the flow (a notice, an error), so the space it takes opens and eases shut
 * instead of snapping: the same grid row as Reveal, but mounted only while `show` or while it leaves. It grows in when
 * `show` turns true (not when it is there from the first draw) and folds away when it turns false, still showing what
 * it last showed, out of reach of the keyboard, the pointer and screen readers meanwhile. The gap its container puts
 * beside it opens and closes with it, so nothing below moves by a gap at the start or the end. Focus inside it as it
 * goes moves on as from a removed item (ui/focusPlace): its list item, the dialog it is in, else the page's main
 * region. Reduced motion: it comes and goes at once.
 */
export function Collapse({ show, className, children }: { show: boolean; className?: string; children: ReactNode }) {
  const { mounted, leaving, entering, onAnimationEnd } = useExit(show);
  const ref = useRef<HTMLDivElement>(null);
  // Each opening is fresh content (so an alert in it is announced again, even if it opens while the last one leaves).
  const [openings, setOpenings] = useState(0);
  const [was, setWas] = useState(show);
  if (was !== show) {
    setWas(show);
    if (show) setOpenings((n) => n + 1);
  }
  // What it last showed, kept while it leaves (the caller's content is usually gone by then).
  const last = useRef(children);
  if (show) last.current = children;
  // Where focus was, while it is inside.
  const focusFrom = useRef<FocusPlace | null>(null);

  useLayoutEffect(() => {
    const el = ref.current;
    const parent = el?.parentElement;
    if (!el || !parent) return;
    const gap = parent.childElementCount > 1 ? parseFloat(getComputedStyle(parent).rowGap) || 0 : 0;
    el.style.setProperty('--collapse-gap', `${gap}px`);
  }, [mounted, show]);

  useLayoutEffect(() => {
    const from = focusFrom.current;
    if (show || !from) return;
    focusFrom.current = null;
    const active = document.activeElement;
    // Focus that has moved on by itself stays put.
    if (active && active !== document.body && !ref.current?.contains(active)) return;
    if (active instanceof HTMLElement && active !== document.body) active.blur();
    focusPlace(from, { preventScroll: true });
  }, [show]);

  if (!mounted) return null;
  return (
    <div
      ref={ref}
      className={cx('v2-collapse', leaving && 'is-leaving', entering && 'is-entering', className)}
      inert={leaving || undefined}
      aria-hidden={leaving || undefined}
      onAnimationEnd={onAnimationEnd}
      onFocus={(e) => {
        if (!leaving) focusFrom.current = placeOf(e.currentTarget);
      }}
      onBlur={(e) => {
        if (!leaving && !e.currentTarget.contains(e.relatedTarget)) focusFrom.current = null;
      }}
    >
      <div key={openings} className="v2-collapse__in">
        {show ? children : last.current}
      </div>
    </div>
  );
}
