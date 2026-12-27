import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { Button } from './Button';
import { cx } from './cx';
import { focusMain, focusPlace, placeOf, type FocusPlace } from './focusPlace';
import { useExit } from './useExit';
import './StickySaveBar.css';

/**
 * A sentence longer than this is "long": it moves to its own row at a wider bar (StickySaveBar.css). Beside the count
 * and buttons at the narrowest bar that keeps a short one there (43.5rem, about 39ch), two lines hold about 90
 * characters of ordinary text; 80 leaves room for long words and wide digits. A sentence that isn't plain text counts
 * as long, so it never runs past two lines.
 */
const LONG_MESSAGE = 80;

export interface StickySaveBarProps {
  /** Number of changed fields; the bar renders nothing at 0. */
  count: number;
  /** Context sentence ("Kiosk settings change on 2 devices. Their launcher restarts on the next sync."). */
  message?: ReactNode;
  onDiscard: () => void;
  onSave: () => void;
  saveLabel?: string;
  discardLabel?: string;
  /** Saving in progress: both buttons disabled, save label swapped. */
  busy?: boolean;
  busyLabel?: string;
  /** Block saving (e.g. assigned apps failed to load) while still showing the bar. */
  saveDisabled?: boolean;
  /** Why saving is blocked, shown on the Save button. */
  saveDisabledReason?: ReactNode;
  className?: string;
}

/**
 * Unsaved-changes bar: sticky 16px above the viewport bottom inside the content column, a floating bar (--elev-float,
 * --radius-card). `role="region"` named "Unsaved changes". While mounted it sets
 * scroll-padding-bottom so a focused field never hides under it (WCAG 2.4.11). On Save or Discard it pops out as it
 * was, hidden from assistive tech and input, rather than vanishing mid-frame. If it held focus as it went, focus goes
 * back to where it came from, not to the page body, where the next Tab would start over at the skip link. Without the
 * bar its place stays held at the end of the page, so a page scrolled to the bottom doesn't jump up when it goes.
 */
export function StickySaveBar({
  count,
  message,
  onDiscard,
  onSave,
  saveLabel = 'Save and apply',
  discardLabel = 'Discard',
  busy,
  busyLabel = 'Saving',
  saveDisabled,
  saveDisabledReason,
  className,
}: StickySaveBarProps) {
  const ref = useRef<HTMLDivElement>(null);
  const visible = count > 0;
  const { mounted, leaving, onAnimationEnd } = useExit(visible);
  // The bar's height as last drawn: the space it leaves behind (a one-row bar's in StickySaveBar.css until then).
  const [space, setSpace] = useState<number>();
  // What the bar last said, kept while it leaves (the count is 0 by then).
  const last = useRef({ count, message, busy });
  if (visible) last.current = { count, message, busy };
  // Where focus came into the bar from (the field before it, for the keyboard), and whether it is still in the bar (a removed bar fires no blur).
  const from = useRef<FocusPlace | null>(null);
  const holds = useRef(false);
  useLayoutEffect(() => {
    if (visible || !holds.current) return;
    holds.current = false;
    const active = document.activeElement;
    // Focus that moved on by itself (a field typed back to its saved value) stays put.
    if (active && active !== document.body && !ref.current?.contains(active)) return;
    if (active instanceof HTMLElement && active !== document.body) active.blur();
    // Without scrolling: Discard leaves the page where it is.
    if (from.current) focusPlace(from.current, { preventScroll: true });
    else focusMain();
  }, [visible]);

  useEffect(() => {
    if (!visible || !ref.current) return;
    const root = document.documentElement;
    const prev = root.style.scrollPaddingBottom;
    const apply = () => {
      const h = ref.current?.offsetHeight ?? 0;
      if (h) setSpace(h);
      root.style.scrollPaddingBottom = `${h + 32}px`;
      // Toasts stack above the bar, never over Save (ui/Toast.css).
      root.style.setProperty('--v2-savebar-offset', `${h + 16}px`);
    };
    apply();
    const ro = new ResizeObserver(apply);
    ro.observe(ref.current);
    return () => {
      ro.disconnect();
      root.style.scrollPaddingBottom = prev;
      root.style.removeProperty('--v2-savebar-offset');
    };
  }, [visible]);

  if (!mounted) return <div className="v2-savebar-space" aria-hidden="true" style={space ? { height: space } : undefined} />;
  const shown = last.current;
  const long = shown.message ? typeof shown.message !== 'string' || shown.message.length > LONG_MESSAGE : false;
  return (
    <div
      ref={ref}
      role={leaving ? undefined : 'region'}
      aria-label={leaving ? undefined : 'Unsaved changes'}
      aria-hidden={leaving || undefined}
      inert={leaving}
      onAnimationEnd={onAnimationEnd}
      onFocus={(e) => {
        holds.current = true;
        const was = e.relatedTarget;
        if (was instanceof HTMLElement && !e.currentTarget.contains(was)) from.current = placeOf(was);
      }}
      onBlur={(e) => {
        if (e.relatedTarget && !e.currentTarget.contains(e.relatedTarget)) holds.current = false;
      }}
      className={cx('v2-savebar', long && 'v2-savebar--long', leaving && 'v2-savebar--leaving', className)}
    >
      <span className="v2-savebar__count" aria-live={leaving ? undefined : 'polite'}>
        <span className="v2-savebar__dot" aria-hidden="true" />
        {shown.count === 1 ? '1 unsaved change' : `${shown.count} unsaved changes`}
      </span>
      {shown.message ? <span className="v2-savebar__msg">{shown.message}</span> : null}
      <div className="v2-savebar__actions">
        <Button size="lg" onClick={onDiscard} disabled={shown.busy}>
          {discardLabel}
        </Button>
        <Button
          size="lg"
          variant="primary"
          className="v2-savebar__save"
          onClick={onSave}
          disabled={saveDisabled}
          disabledReason={saveDisabledReason}
          pending={shown.busy}
          pendingLabel={busyLabel}
        >
          {saveLabel}
        </Button>
      </div>
    </div>
  );
}
