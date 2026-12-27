import { useEffect, useId, useRef, useState, type PointerEvent, type ReactNode } from 'react';
import * as P from '@radix-ui/react-popover';
import { cx } from './cx';
import { HOVER_DELAY_MS } from './Tooltip';
import './Overlay.css';
import './Toggletip.css';

/**
 * A mark or tag that explains itself on a tap, a click, Enter or Space (Radix Popover), for meaning that won't fit
 * beside it as text. A Tooltip opens on hover and keyboard focus only, so a phone never shows it.
 *
 * Focus stays on the button: Escape, a click outside or Tab closes the bubble. The button is named by its text (or
 * `label`, for a mark with none) and described by the explanation, so a screen reader hears it without opening it.
 *
 * With `hover`, a mouse resting on the button opens it too, after a tooltip's delay, and leaving the button and the
 * bubble closes it again; a click, Enter or Space while it is open that way keeps it open. Closing one the mouse
 * opened leaves the focus where it was. Touch is unchanged.
 */
export function Toggletip({
  content,
  label,
  hover = false,
  className,
  children,
}: {
  /** The explanation, in the bubble. */
  content: ReactNode;
  /** The button's name when its children have no text (a dot). */
  label?: string;
  /** A mouse resting on it opens it as well. */
  hover?: boolean;
  className?: string;
  children: ReactNode;
}) {
  const id = useId();
  // A bubble that only repeats the name ("In sync" on a dot named "In sync") describes nothing new.
  const describe = content !== label;
  const [open, setOpen] = useState(false);
  // Open because the mouse rests on it, not because it was clicked: leaving closes it, a click keeps it.
  const [hovered, setHovered] = useState(false);
  /** The bubble open now, or closing, never had a click, a key or the focus: the focus isn't its to give back. */
  const mouseOnly = useRef(false);
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined);
  useEffect(() => () => clearTimeout(timer.current), []);
  const change = (next: boolean) => {
    clearTimeout(timer.current);
    if (next) mouseOnly.current = false;
    setHovered(false);
    setOpen(next);
  };
  const later = (next: boolean, ms: number) => (e: PointerEvent) => {
    if (!hover || e.pointerType !== 'mouse' || (open && !hovered)) return;
    clearTimeout(timer.current);
    timer.current = setTimeout(() => {
      if (next) mouseOnly.current = true;
      setHovered(next);
      setOpen(next);
    }, ms);
  };
  // Moving from the button to the bubble crosses a gap: closing waits a moment so the bubble can be reached.
  const onEnter = later(true, HOVER_DELAY_MS);
  const stay = (e: PointerEvent) => {
    if (hovered && e.pointerType === 'mouse') clearTimeout(timer.current);
  };
  const onLeave = later(false, 100);
  return (
    <P.Root open={open} onOpenChange={change}>
      <P.Trigger asChild>
        <button
          type="button"
          className={cx('v2-toggletip', className)}
          aria-label={label}
          aria-describedby={describe ? id : undefined}
          // The bubble is a tooltip, not the dialog Popover's trigger announces; the child's value wins the merge.
          aria-haspopup={undefined}
          onPointerEnter={(e) => (hovered ? stay(e) : onEnter(e))}
          onPointerLeave={onLeave}
          onClick={(e) => {
            // A tap opens the bubble and nothing else: not the row or card the tag sits in. Popover still toggles.
            e.stopPropagation();
            // Opened by the pointer resting on it: the click keeps it open rather than closing it.
            if (!hovered) return;
            e.preventDefault();
            change(true);
          }}
        >
          {children}
        </button>
      </P.Trigger>
      {describe ? (
        <span id={id} hidden>
          {content}
        </span>
      ) : null}
      <P.Portal>
        <P.Content
          side="top"
          sideOffset={6}
          collisionPadding={8}
          role="tooltip"
          className="v2-tooltip v2-toggletip__tip"
          onOpenAutoFocus={(e) => e.preventDefault()}
          onCloseAutoFocus={(e) => {
            if (mouseOnly.current) e.preventDefault();
          }}
          // Clicked, the bubble takes the focus: closing gives it to the button rather than losing it.
          onFocus={() => (mouseOnly.current = false)}
          onPointerEnter={stay}
          onPointerLeave={onLeave}
          // Portalled, a click on the bubble still bubbles through React to a clickable row or card: not theirs.
          onClick={(e) => e.stopPropagation()}
        >
          {content}
        </P.Content>
      </P.Portal>
    </P.Root>
  );
}
