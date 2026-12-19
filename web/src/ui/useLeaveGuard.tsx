import { useCallback, useEffect, useRef, useState } from 'react';
import { useBlocker, useNavigate } from 'react-router';
import { DiscardDialog } from './Modal';
import { afterExits } from './useExit';

/**
 * Asks before unsaved edits are lost ("warn on route leave"): any in-app navigation to another page
 * (links, the browser's Back and Forward, programmatic navigation) is held by react-router's useBlocker and the
 * "Leave without saving?" dialog decides; closing or reloading the tab gets the browser's own prompt
 * (`beforeunload`). A change of #hash on the same page is not a leave.
 *
 * Returns `navigate` for in-page buttons (it is held like a link), `exit` for the page's own way out after Save or
 * Delete (never held, and it replaces the page's history entry so Back from the next page does not reopen it), and
 * the dialog to render. Each goes once a closing dialog or menu has played its exit (afterExits), this one included.
 */
export function useLeaveGuard(dirty: boolean, count: number) {
  const navigate = useNavigate();
  const bypassed = useRef(false);
  const blocker = useBlocker(
    ({ currentLocation, nextLocation }) =>
      dirty &&
      !bypassed.current &&
      (currentLocation.pathname !== nextLocation.pathname || currentLocation.search !== nextLocation.search),
  );

  useEffect(() => {
    if (!dirty) return;
    const onBeforeUnload = (e: BeforeUnloadEvent) => {
      if (bypassed.current) return;
      e.preventDefault();
      e.returnValue = '';
    };
    window.addEventListener('beforeunload', onBeforeUnload);
    return () => window.removeEventListener('beforeunload', onBeforeUnload);
  }, [dirty]);

  // Leaving was chosen: the question closes, and the page changes after it.
  const [going, setGoing] = useState(false);
  if (going && blocker.state !== 'blocked') setGoing(false);

  // A navigation this guard will hold changes no page: the dialog that asked for it hands focus back as usual, so the
  // leave question opens from (and Keep editing returns to) its opener.
  const go = useCallback(
    (to: string) => afterExits(() => void navigate(to), { pageChange: !dirty || bypassed.current }),
    [navigate, dirty],
  );

  /** The page's own exit (after Save or Delete): no prompt, and the page's entry is replaced by the destination. */
  const exit = useCallback(
    (to: string, state?: unknown) => {
      bypassed.current = true;
      afterExits(() => void navigate(to, { replace: true, state }));
    },
    [navigate],
  );

  const dialog = (
    <DiscardDialog
      open={blocker.state === 'blocked' && !going}
      title="Leave without saving?"
      description={count === 1 ? '1 unsaved change will be lost.' : `${count} unsaved changes will be lost.`}
      leaveLabel="Leave without saving"
      onKeep={() => blocker.reset?.()}
      onLeave={() => {
        bypassed.current = true;
        setGoing(true);
        const proceed = blocker.proceed;
        afterExits(() => proceed?.());
      }}
    />
  );

  return { navigate: go, exit, dialog };
}
