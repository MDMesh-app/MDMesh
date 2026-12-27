import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import { Button, IconButton } from './Button';
import { cx } from './cx';
import { IconClose, IconUndo } from './icons';
import { useExit } from './useExit';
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

const undoMessages = defineMessages<Record<'undo' | 'undoing' | 'dismiss', NoMessageValues>>({
  undo: { id: 'ui.undo.action', defaultMessage: 'Undo' },
  undoing: { id: 'ui.undo.pending', defaultMessage: 'Undoing' },
  dismiss: { id: 'ui.undo.dismiss', defaultMessage: 'Dismiss' },
});

/**
 * Floating 5-second Optimistic Undo bar (#7): lets reversible fleet actions (like moving a device to another
 * configuration) apply immediately and revert in one click before the linear hairline finishes.
 */
export function UndoProvider({ children }: { children: ReactNode }) {
  const intl = useIntl();
  const [active, setActive] = useState<ActiveUndo | null>(null);
  const [undoing, setUndoing] = useState(false);
  const [paused, setPaused] = useState(false);
  const seq = useRef(0);
  const timer = useRef<number | null>(null);
  const startedAt = useRef(0);
  const remaining = useRef(UNDO_MS);
  const undoingRef = useRef(false);
  const lastActive = useRef<ActiveUndo | null>(null);
  if (active) lastActive.current = active;

  const { mounted, leaving, onAnimationEnd } = useExit(active !== null);

  const clearTimer = useCallback(() => {
    if (timer.current !== null) {
      window.clearTimeout(timer.current);
      timer.current = null;
    }
  }, []);

  const scheduleExpiry = useCallback(
    (id: number, ms: number) => {
      clearTimer();
      startedAt.current = Date.now();
      remaining.current = ms;
      timer.current = window.setTimeout(() => {
        setActive((cur) => (cur?.id === id ? null : cur));
        timer.current = null;
      }, ms);
    },
    [clearTimer],
  );

  const dismiss = useCallback(() => {
    clearTimer();
    undoingRef.current = false;
    setActive(null);
    setUndoing(false);
    setPaused(false);
  }, [clearTimer]);

  const show = useCallback(
    (offer: UndoOffer) => {
      clearTimer();
      const id = ++seq.current;
      undoingRef.current = false;
      setUndoing(false);
      setPaused(false);
      setActive({ ...offer, id });
      scheduleExpiry(id, UNDO_MS);
    },
    [clearTimer, scheduleExpiry],
  );

  const hold = useCallback(() => {
    if (!active || undoingRef.current || timer.current === null) return;
    const elapsed = Date.now() - startedAt.current;
    remaining.current = Math.max(250, remaining.current - elapsed);
    clearTimer();
    setPaused(true);
  }, [active, clearTimer]);

  const release = useCallback(() => {
    if (!active || undoingRef.current) return;
    setPaused(false);
    scheduleExpiry(active.id, remaining.current);
  }, [active, scheduleExpiry]);

  useEffect(() => clearTimer, [clearTimer]);

  const runUndo = async () => {
    if (!active || undoingRef.current) return;
    const id = active.id;
    undoingRef.current = true;
    clearTimer();
    setPaused(false);
    setUndoing(true);
    try {
      await active.onUndo();
    } finally {
      if (seq.current === id) {
        undoingRef.current = false;
        setUndoing(false);
      }
      setActive((cur) => (cur?.id === id ? null : cur));
    }
  };

  const value = useMemo(() => ({ show, dismiss }), [show, dismiss]);
  const shown = active ?? lastActive.current;

  return (
    <UndoContext.Provider value={value}>
      {children}
      {mounted && shown
        ? createPortal(
            <div
              key={shown.id}
              className={cx('v2-undobar', paused && 'is-paused')}
              data-state={leaving ? 'closed' : 'open'}
              role={leaving ? undefined : 'status'}
              aria-live={leaving ? undefined : 'polite'}
              aria-hidden={leaving || undefined}
              inert={leaving}
              onAnimationEnd={onAnimationEnd}
              onPointerEnter={hold}
              onPointerLeave={release}
              onFocus={hold}
              onBlur={(e) => {
                if (!e.currentTarget.contains(e.relatedTarget as Node | null)) release();
              }}
            >
              {!undoing ? <span className="v2-undobar__timer" aria-hidden="true" /> : null}
              <div className="v2-undobar__text">
                <span className="v2-undobar__title">{shown.title}</span>
                {shown.detail ? <span className="v2-undobar__detail">{shown.detail}</span> : null}
              </div>
              <div className="v2-undobar__actions">
                <Button
                  size="sm"
                  variant="primary"
                  icon={<IconUndo size={14} />}
                  pending={undoing}
                  pendingLabel={intl.formatMessage(undoMessages.undoing)}
                  onClick={() => void runUndo()}
                >
                  {intl.formatMessage(undoMessages.undo)}
                </Button>
                <IconButton size="xs" label={intl.formatMessage(undoMessages.dismiss)} onClick={dismiss}>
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
