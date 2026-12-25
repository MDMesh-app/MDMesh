import { cloneElement, createContext, useContext, useId, type ReactElement, type ReactNode } from 'react';
import * as T from '@radix-ui/react-tooltip';
import './Overlay.css';

const Provided = createContext(false);

/**
 * When focus last moved by the keyboard (Tab, arrows, Home/End). A tooltip opens on focus only then: focus a script
 * sets (a dialog focusing its first control as it opens) shows none, so the dialog's first Escape closes the dialog.
 */
let keyboardMoveAt = -Infinity;
const MOVE_KEYS = new Set(['Tab', 'ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'Home', 'End']);
if (typeof document !== 'undefined') {
  document.addEventListener(
    'keydown',
    (e) => {
      if (MOVE_KEYS.has(e.key)) keyboardMoveAt = performance.now();
    },
    true,
  );
}
const KEYBOARD_FOCUS_MS = 300;

/** How long the pointer rests on a mark before its tooltip (or a hover-opening Toggletip) shows. */
export const HOVER_DELAY_MS = 400;

/** Wraps the app once (App.tsx): one hover delay for every tooltip, and moving between triggers skips it. */
export function TooltipProvider({ children }: { children: ReactNode }) {
  return (
    <T.Provider delayDuration={HOVER_DELAY_MS} skipDelayDuration={300}>
      <Provided.Provider value>{children}</Provided.Provider>
    </T.Provider>
  );
}

/**
 * A short label on hover or keyboard focus (Radix Tooltip), in place of the native `title`: it shows for keyboard
 * users too and stays on screen while pointed at. Its content is a description, not the control's name: an icon
 * button still needs its `label`. The child must take a ref (a DOM element or a forwardRef component).
 */
export function Tooltip({
  content,
  side = 'top',
  children,
}: {
  content: ReactNode;
  side?: 'top' | 'bottom' | 'left' | 'right';
  children: ReactElement;
}) {
  const provided = useContext(Provided);
  const descId = useId();
  const empty = content === null || content === undefined || content === '';
  // A disabled control gets no pointer events: the tooltip goes on a wrapper the pointer reaches instead. A child that
  // takes `disabled` at all is always wrapped, enabled or not and with text or none: switching the wrapper on and off
  // would remount the control (it loses focus, and a dialog it opened has nothing to return focus to).
  const props = children.props as { disabled?: boolean; 'aria-describedby'?: string };
  const wrapped = 'disabled' in props;
  if (empty && !wrapped) return children;
  // Wrapped, the trigger is the wrapper, so Radix describes it, not the control: the control names the text itself.
  const target = wrapped ? (
    <span className="v2-tooltip-wrap">
      {empty
        ? children
        : cloneElement(children as ReactElement<Record<string, unknown>>, {
            'aria-describedby': [props['aria-describedby'], descId].filter(Boolean).join(' '),
          })}
      {empty ? null : (
        <span id={descId} hidden>
          {content}
        </span>
      )}
    </span>
  ) : (
    children
  );
  const tip = (
    <T.Root>
      <T.Trigger
        asChild
        onFocus={(e) => {
          if (performance.now() - keyboardMoveAt > KEYBOARD_FOCUS_MS) e.preventDefault();
        }}
      >
        {target}
      </T.Trigger>
      {empty ? null : (
        <T.Portal>
          <T.Content side={side} sideOffset={6} collisionPadding={8} className="v2-tooltip">
            {content}
          </T.Content>
        </T.Portal>
      )}
    </T.Root>
  );
  // Rendered outside the app's provider (a component on its own, in a test or an extension's preview): its own.
  return provided ? tip : <TooltipProvider>{tip}</TooltipProvider>;
}
