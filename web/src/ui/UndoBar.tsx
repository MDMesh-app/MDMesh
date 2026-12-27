import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { Button, IconButton } from './Button';
import { IconClose, IconUndo } from './icons';
import './UndoBar.css';

export interface UndoOffer {
  /** Short statement of what just happened, e.g. "Moved WH-SCAN-04 to Lobby Kiosks". */
  title: string;
  /** Optional quiet sub-line. */
  detail?: string;
  /** Runs when the user clicks Undo before the countdown expires. */
  onUndo: () => Promise<void> | void;
}

interface UndoContextValue {
  show: (offer: UndoOffer) => void;
  dismiss: () => void;
}

const UndoContext = createContext<UndoContextValue>({
  show: () => {},
  dismiss: () => {},
});

export function useUndo(): UndoContextValue {
  return useContext(UndoContext);
}

const UNDO_MS = 5000;

interface ActiveUndo extends UndoOffer {
  id: number;
}

/**
 * Floating 5-second Optimistic Undo bar (#7): lets reversible fleet actions (like moving a device to another
 * configuration) apply immediately and revert in one click before the linear hairline finishes.
 */
export function UndoProvider({ children }: { children: ReactNode }) {
  const [active, setActive] = useState<ActiveUndo | null>(null);
  const [undoing, setUndoing] = useState(false);
  const seq = useRef(0);
  const timer = useRef<number | null>(null);

  const clearTimer = useCallback(() => {
    if (timer.current !== null) {
      window.clearTimeout(timer.current);
      timer.current = null;
    }
  }, []);

  const dismiss = useCallback(() => {
    clearTimer();
    setActive(null);
    setUndoing(false);
  }, [clearTimer]);

  const show = useCallback(
    (offer: UndoOffer) => {
      clearTimer();
      const id = ++seq.current;
      setUndoing(false);
      setActive({ ...offer, id });
      timer.current = window.setTimeout(() => {
        setActive((cur) => (cur?.id === id ? null : cur));
        timer.current = null;
      }, UNDO_MS);
    },
    [clearTimer],
  );

  useEffect(() => clearTimer, [clearTimer]);

  const runUndo = async () => {
    if (!active || undoing) return;
    clearTimer();
    setUndoing(true);
    try {
      await active.onUndo();
    } finally {
      setActive(null);
      setUndoing(false);
    }
  };

  const value = useMemo(() => ({ show, dismiss }), [show, dismiss]);

  return (
    <UndoContext.Provider value={value}>
      {children}
      {active
        ? createPortal(
            <div key={active.id} className="v2-undobar" role="status" aria-live="polite">
              {!undoing ? <span className="v2-undobar__timer" aria-hidden="true" /> : null}
              <div className="v2-undobar__text">
                <span className="v2-undobar__title">{active.title}</span>
                {active.detail ? <span className="v2-undobar__detail">{active.detail}</span> : null}
              </div>
              <div className="v2-undobar__actions">
                <Button
                  size="sm"
                  variant="primary"
                  icon={<IconUndo size={14} />}
                  pending={undoing}
                  pendingLabel="Undoing"
                  onClick={() => void runUndo()}
                >
                  Undo
                </Button>
                <IconButton size="xs" label="Dismiss" onClick={dismiss}>
                  <IconClose size={14} />
                </IconButton>
              </div>
            </div>,
            document.body,
          )
        : null}
    </UndoContext.Provider>
  );
}
