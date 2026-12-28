import { useLayoutEffect, useRef, type FocusEvent, type RefObject } from 'react';
import { handFocusBack, placeOf, type FocusPlace } from './focusPlace';

/**
 * A bar that goes inert when `on` goes false (the save bar, the selection bar) and held focus then gives it back to
 * where it came into the bar from (the field before it, for the keyboard), else to the main region (handFocusBack).
 * Returns the bar's onFocus and onBlur. `holds`: whether focus is still in the bar (a removed bar fires no blur).
 */
export function useFocusHandBack(on: boolean, ref: RefObject<HTMLElement | null>) {
  const from = useRef<FocusPlace | null>(null);
  const holds = useRef(false);
  useLayoutEffect(() => {
    if (on || !holds.current) return;
    holds.current = false;
    handFocusBack(ref.current, from.current);
  }, [on, ref]);
  return {
    onFocus: (e: FocusEvent<HTMLElement>) => {
      holds.current = true;
      const was = e.relatedTarget;
      if (was instanceof HTMLElement && !e.currentTarget.contains(was)) from.current = placeOf(was);
    },
    onBlur: (e: FocusEvent<HTMLElement>) => {
      if (e.relatedTarget && !e.currentTarget.contains(e.relatedTarget)) holds.current = false;
    },
  };
}
