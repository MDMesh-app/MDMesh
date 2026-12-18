import type { ReactNode } from 'react';
import { cx } from './cx';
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
