import { useId, useState, type ReactNode, type Ref } from 'react';
import { cx } from './cx';
import { Reveal } from './Reveal';
import './Disclosure.css';

/**
 * A summary that opens a part of the page in place, as `<details>` does, with the console's motion: the body is a
 * Reveal, so it glides open and folds shut (--dur-expand, --dur-enter; at once with reduced motion) and stays mounted
 * while closed, inert and hidden. The summary is a button with `aria-expanded` and the drawn chevron (tokens.css).
 * Space between the summary and the body goes inside the body (a margin on its first child), so it opens with it.
 * Uncontrolled from `defaultOpen`, or controlled with `open` and `onOpenChange`.
 */
export function Disclosure({
  summary,
  summaryId,
  defaultOpen = false,
  open: controlled,
  onOpenChange,
  className,
  ref,
  children,
}: {
  summary: ReactNode;
  /** For a heading reference (aria-labelledby) to the summary. */
  summaryId?: string;
  defaultOpen?: boolean;
  open?: boolean;
  onOpenChange?: (open: boolean) => void;
  className?: string;
  ref?: Ref<HTMLDivElement>;
  children: ReactNode;
}) {
  const [own, setOwn] = useState(defaultOpen);
  const open = controlled ?? own;
  const bodyId = useId();
  return (
    <div ref={ref} className={cx('v2-disclosure', open && 'is-open', className)}>
      <button
        type="button"
        id={summaryId}
        className="v2-disclosure__summary"
        aria-expanded={open}
        aria-controls={bodyId}
        onClick={() => {
          setOwn(!open);
          onOpenChange?.(!open);
        }}
      >
        {summary}
      </button>
      <Reveal open={open} id={bodyId} className="v2-disclosure__body">
        {children}
      </Reveal>
    </div>
  );
}
