import { useId, type ReactNode } from 'react';
import * as P from '@radix-ui/react-popover';
import { cx } from './cx';
import './Overlay.css';
import './Toggletip.css';

/**
 * A mark or tag that explains itself on a tap, a click, Enter or Space (Radix Popover), for meaning that won't fit
 * beside it as text. A Tooltip opens on hover and keyboard focus only, so a phone never shows it.
 *
 * Focus stays on the button: Escape, a click outside or Tab closes the bubble. The button is named by its text (or
 * `label`, for a mark with none) and described by the explanation, so a screen reader hears it without opening it.
 */
export function Toggletip({
  content,
  label,
  className,
  children,
}: {
  /** The explanation, in the bubble. */
  content: ReactNode;
  /** The button's name when its children have no text (a dot). */
  label?: string;
  className?: string;
  children: ReactNode;
}) {
  const id = useId();
  // A bubble that only repeats the name ("In sync" on a dot named "In sync") describes nothing new.
  const describe = content !== label;
  return (
    <P.Root>
      <P.Trigger asChild>
        <button
          type="button"
          className={cx('v2-toggletip', className)}
          aria-label={label}
          aria-describedby={describe ? id : undefined}
          // The bubble is a tooltip, not the dialog Popover's trigger announces; the child's value wins the merge.
          aria-haspopup={undefined}
          // A tap opens the bubble and nothing else: not the row or card the tag sits in. Popover still toggles.
          onClick={(e) => e.stopPropagation()}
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
          // Portalled, a click on the bubble still bubbles through React to a clickable row or card: not theirs.
          onClick={(e) => e.stopPropagation()}
        >
          {content}
        </P.Content>
      </P.Portal>
    </P.Root>
  );
}
