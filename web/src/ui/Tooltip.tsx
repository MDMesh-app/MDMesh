import {
  cloneElement,
  createContext,
  useContext,
  useId,
  useRef,
  useState,
  type ReactElement,
  type ReactNode,
} from 'react';
import * as T from '@radix-ui/react-tooltip';
import { useFollowPointer, type PointerAt } from './useFollowPointer';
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

const REDUCE_MOTION = '(prefers-reduced-motion: reduce)';

/**
 * A short label on hover or keyboard focus (Radix Tooltip), in place of the native `title`: it shows for keyboard
 * users too. Opened by the pointer, it appears below-right of it and trails it (useFollowPointer); opened by keyboard
 * focus, or with reduced motion, it sits beside the control and stays put. Touch opens none. Its content is a
 * description, not the control's name: an icon button still needs its `label`. The child must take a ref (a DOM
 * element or a forwardRef component).
 */
export function Tooltip({
  content,
  side = 'top',
  children,
}: {
  content: ReactNode;
  /** Where it sits beside the control, when it doesn't follow the pointer. */
  side?: 'top' | 'bottom' | 'left' | 'right';
  children: ReactElement;
}) {
  const provided = useContext(Provided);
  const descId = useId();
  /** What last moved onto the trigger, and where the pointer was: read when the tooltip opens. */
  const via = useRef<'pointer' | 'focus'>('focus');
  const pointer = useRef<PointerAt>({ x: 0, y: 0 });
  // Set as it opens and kept through the closing fade, so the tip doesn't jump back beside the control as it fades.
  const [follow, setFollow] = useState(false);
  const followRef = useFollowPointer(follow, pointer);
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
    <T.Root
      onOpenChange={(open) => {
        if (open) setFollow(via.current === 'pointer' && !window.matchMedia?.(REDUCE_MOTION).matches);
      }}
      // A tip that trails the pointer is never hovered on its own: leaving the control closes it.
      disableHoverableContent={follow}
    >
      <T.Trigger
        asChild
        onPointerMove={(e) => {
          // A touch moves here too, harmlessly: Radix opens no tooltip for touch, and keyboard focus resets this.
          via.current = 'pointer';
          pointer.current = { x: e.clientX, y: e.clientY };
        }}
        onFocus={(e) => {
          if (performance.now() - keyboardMoveAt > KEYBOARD_FOCUS_MS) e.preventDefault();
          else via.current = 'focus';
        }}
      >
        {target}
      </T.Trigger>
      {empty ? null : (
        <T.Portal>
          <T.Content
            ref={followRef}
            side={side}
            sideOffset={6}
            collisionPadding={8}
            className={follow ? 'v2-tooltip v2-tooltip--follow' : 'v2-tooltip'}
          >
            {content}
          </T.Content>
        </T.Portal>
      )}
    </T.Root>
  );
  // Rendered outside the app's provider (a component on its own, in a test or an extension's preview): its own.
  return provided ? tip : <TooltipProvider>{tip}</TooltipProvider>;
}
