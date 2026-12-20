import { useEffect, useRef, type ReactNode } from 'react';
import { Button } from './Button';
import { cx } from './cx';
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
 * scroll-padding-bottom so a focused field never hides under it (WCAG 2.4.11).
 */
export function StickySaveBar({
  count,
  message,
  onDiscard,
  onSave,
  saveLabel = 'Save and apply',
  discardLabel = 'Discard',
  busy,
  busyLabel = 'Saving…',
  saveDisabled,
  saveDisabledReason,
  className,
}: StickySaveBarProps) {
  const ref = useRef<HTMLDivElement>(null);
  const visible = count > 0;

  useEffect(() => {
    if (!visible || !ref.current) return;
    const root = document.documentElement;
    const prev = root.style.scrollPaddingBottom;
    const apply = () => {
      const h = ref.current?.offsetHeight ?? 0;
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

  if (!visible) return null;
  const long = message ? typeof message !== 'string' || message.length > LONG_MESSAGE : false;
  return (
    <div
      ref={ref}
      role="region"
      aria-label="Unsaved changes"
      className={cx('v2-savebar', long && 'v2-savebar--long', className)}
    >
      <span className="v2-savebar__count" aria-live="polite">
        <span className="v2-savebar__dot" aria-hidden="true" />
        {count === 1 ? '1 unsaved change' : `${count} unsaved changes`}
      </span>
      {message ? <span className="v2-savebar__msg">{message}</span> : null}
      <div className="v2-savebar__actions">
        <Button size="lg" onClick={onDiscard} disabled={busy}>
          {discardLabel}
        </Button>
        <Button
          size="lg"
          variant="primary"
          className="v2-savebar__save"
          onClick={onSave}
          disabled={saveDisabled}
          disabledReason={saveDisabledReason}
          pending={busy}
          pendingLabel={busyLabel}
        >
          {saveLabel}
        </Button>
      </div>
    </div>
  );
}
