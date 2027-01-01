import { useCallback, useEffect, useId, useInsertionEffect, useRef, useState, type ReactNode, type RefObject } from 'react';
import * as D from '@radix-ui/react-dialog';
import { FormattedMessage } from 'react-intl';
import { Button, IconButton } from './Button';
import { IconClose } from './icons';
import { cx } from './cx';
import { FOCUSABLE, focusMain, focusPlace, placeOf, type FocusPlace } from './focusPlace';
import './Modal.css';

export interface ModalProps {
  open: boolean;
  /** Called on Escape, the close button and (unless disabled) a backdrop click. */
  onClose: () => void;
  title: ReactNode;
  /** One line under the title; also the dialog's accessible description. */
  description?: ReactNode;
  children?: ReactNode;
  /** Buttons row, right-aligned (put the primary action last). */
  footer?: ReactNode;
  /** Width: `sm` 400 · `md` 520 (default) · `lg` 720 · `full` the whole viewport (full-screen QR code). */
  size?: 'sm' | 'md' | 'lg' | 'full';
  /**
   * Element to focus on open. Default: the first control in the body (or the first to appear there, for a body that
   * loads after opening), else the footer's first button (the safe one, Cancel), else the close button.
   */
  initialFocus?: RefObject<HTMLElement | null>;
  /** Keep the dialog open on backdrop clicks. */
  dismissOnBackdrop?: boolean;
  /**
   * Unsaved input: a backdrop click does nothing, and Escape asks "Discard changes?" before closing. Pass false while
   * the dialog can't close (a save running), so it offers no Discard it couldn't honour.
   */
  dirty?: boolean;
  /** `alertdialog` for destructive confirmations: a click outside never dismisses it. */
  role?: 'dialog' | 'alertdialog';
  className?: string;
}

/**
 * Whether the body is a Tab stop of its own: while it scrolls and nothing in it is (a release's notes without a link),
 * so a keyboard can reach it and scroll it. Chromium does this for any such scroller; Safari doesn't. Kept up to date
 * as the body or its content resizes and as its content changes.
 */
function useScrollStop(el: HTMLDivElement | null, open: boolean): boolean {
  const [stop, setStop] = useState(false);
  useEffect(() => {
    if (!open || !el) return;
    const update = () => {
      const scrolls = el.scrollHeight > el.clientHeight + 1;
      const tabbable = Array.from(el.querySelectorAll<HTMLElement>(FOCUSABLE)).some((x) => x.getClientRects().length > 0);
      // Kept while it has focus: dropping it then would drop focus out of the dialog.
      setStop((was) => (scrolls && !tabbable) || (was && document.activeElement === el));
    };
    const sizes = new ResizeObserver(update);
    const watch = () => {
      sizes.observe(el);
      for (const child of Array.from(el.children)) sizes.observe(child);
    };
    const changes = new MutationObserver(() => {
      watch();
      update();
    });
    watch();
    el.addEventListener('focusout', update); // a stop kept only for focus goes once focus leaves
    changes.observe(el, { childList: true, subtree: true, attributes: true, attributeFilter: ['hidden', 'disabled', 'tabindex', 'href'] });
    update();
    return () => {
      sizes.disconnect();
      changes.disconnect();
      el.removeEventListener('focusout', update);
      setStop(false);
    };
  }, [el, open]);
  return stop;
}

/** The first control in `root` that is drawn (one in a collapsed part has no boxes), else the first not `hidden`. */
function firstControl(root: Element | null): HTMLElement | undefined {
  const controls = Array.from(root?.querySelectorAll<HTMLElement>(FOCUSABLE) ?? []);
  return controls.find((x) => x.getClientRects().length > 0) ?? controls.find((x) => !x.closest('[hidden]'));
}

/**
 * Asks before unsaved input is lost: Keep editing, or the way out. An alertdialog, so it opens on Keep editing (its
 * footer's first button) and a click outside never dismisses it. The page's leave guard and a dirty Modal's Escape.
 */
export function DiscardDialog({
  open,
  title,
  description,
  leaveLabel,
  onKeep,
  onLeave,
}: {
  open: boolean;
  title: ReactNode;
  description: ReactNode;
  leaveLabel: ReactNode;
  onKeep: () => void;
  onLeave: () => void;
}) {
  return (
    <Modal
      open={open}
      onClose={onKeep}
      role="alertdialog"
      size="sm"
      title={title}
      description={description}
      footer={
        <>
          <Button size="lg" onClick={onKeep}>
            <FormattedMessage id="ui.discard.keep" defaultMessage="Keep editing" />
          </Button>
          <Button size="lg" variant="danger" onClick={onLeave}>
            {leaveLabel}
          </Button>
        </>
      }
    />
  );
}

/**
 * Modal dialog on Radix Dialog: the page behind is inert and doesn't scroll, Escape closes, Tab stays inside, and
 * focus returns to the element that opened it. Opens with a short scale-and-fade (180ms) and closes with the same
 * reversed (120ms) while `open` goes false; reduced motion makes both instant. r12 panel on the --elev-3 shadow over a
 * navy scrim; a header (title, description, close) and footer that stay put while a tall body scrolls.
 */
export function Modal({
  open,
  onClose,
  title,
  description,
  children,
  footer,
  size = 'md',
  initialFocus,
  dismissOnBackdrop = true,
  dirty = false,
  role = 'dialog',
  className,
}: ModalProps) {
  const closeRef = useRef<HTMLButtonElement>(null);
  const footRef = useRef<HTMLDivElement>(null);
  // Focus put outside the body on open because the body had no control yet: moved to the body's first control once
  // one appears, unless focus has moved on by then.
  const awaitingBody = useRef<HTMLElement | null>(null);
  const [asking, setAsking] = useState(false);
  // The body as state, not only a ref: the portal mounts it after this component, and the scroll stop watches it.
  const [body, setBody] = useState<HTMLDivElement | null>(null);
  const bodyRef = useRef<HTMLDivElement | null>(null);
  const returnTo = useRef<FocusPlace | null>(null);
  // The opener, taken as `open` turns true, before the content mounts: a field in the body with `autoFocus` takes
  // focus before Radix's onOpenAutoFocus runs, so focus then is already inside the dialog.
  const wasOpen = useRef(false);
  useInsertionEffect(() => {
    if (open && !wasOpen.current) {
      // No opener (a dialog that opens on its own, What's new) leaves focus on the page body: none to return to.
      const active = document.activeElement;
      returnTo.current = active instanceof HTMLElement && active !== document.body ? placeOf(active) : null;
    }
    wasOpen.current = open;
  }, [open]);
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;
  const scrollStop = useScrollStop(body, open && !!children);
  // A stable ref callback (an inline one runs again on every render, with null and then the element).
  const bodyCallback = useCallback((el: HTMLDivElement | null) => {
    bodyRef.current = el;
    setBody(el);
  }, []);
  const alert = role === 'alertdialog';
  const titleId = useId();

  useEffect(() => {
    if (!open || !body) return;
    const watch = new MutationObserver(() => {
      const waiting = awaitingBody.current;
      if (!waiting) return;
      if (document.activeElement !== waiting) {
        awaitingBody.current = null;
        return;
      }
      const first = firstControl(body);
      if (first) {
        awaitingBody.current = null;
        first.focus();
      }
    });
    watch.observe(body, { childList: true, subtree: true });
    return () => watch.disconnect();
  }, [body, open]);

  // A refusal (a role="alert" added to the body, the console's pattern) shows wherever the body is scrolled to: Save is
  // in the footer, so it can be pressed with the refusal's place out of view.
  useEffect(() => {
    if (!open || !body) return;
    const watch = new MutationObserver((changes) => {
      for (const node of changes.flatMap((c) => Array.from(c.addedNodes))) {
        if (!(node instanceof Element)) continue;
        const alert = node.matches('[role="alert"]') ? node : node.querySelector('[role="alert"]');
        alert?.scrollIntoView?.({ block: 'nearest' });
      }
    });
    watch.observe(body, { childList: true, subtree: true });
    return () => watch.disconnect();
  }, [body, open]);

  return (
    <D.Root
      open={open}
      onOpenChange={(next) => {
        if (!next) onCloseRef.current();
      }}
    >
      <D.Portal>
        {/* A press on the scrim leaves focus where it was: a browser would move it to the page body, outside the dialog
            that stays open (a dialog with unsaved input or an alert), and Escape's question would then have no field to
            return focus to. */}
        <D.Overlay className="v2-modal__scrim" onMouseDown={(e) => e.preventDefault()} />
        <D.Content
          role={alert ? 'alertdialog' : 'dialog'}
          {...(description ? {} : { 'aria-describedby': undefined })}
          className={cx('v2-modal', `v2-modal--${size}`, className)}
          onOpenAutoFocus={(e) => {
            // The caller's target, else the first control in the body, else the footer's first (the safe Cancel or
            // Keep editing), else the close button: never the close button ahead of the content (Radix's default is
            // the first focusable in the dialog, which is the close button).
            e.preventDefault();
            // Fallback for an opener not seen as `open` turned true; never an element inside this dialog.
            const active = document.activeElement;
            if (
              !returnTo.current &&
              active instanceof HTMLElement &&
              active !== document.body &&
              !(e.currentTarget as Node).contains(active)
            ) {
              returnTo.current = placeOf(active);
            }
            const inBody = initialFocus?.current ?? firstControl(bodyRef.current);
            const target = inBody ?? firstControl(footRef.current) ?? closeRef.current;
            target?.focus();
            awaitingBody.current = inBody || !bodyRef.current ? null : (target ?? null);
          }}
          onCloseAutoFocus={(e) => {
            // Back to the element that opened the dialog (there is no Radix trigger to return to), or, when what
            // the dialog did removed it with its list item (a Delete), to the item's neighbour (ui/focusPlace).
            e.preventDefault();
            awaitingBody.current = null;
            if (returnTo.current) focusPlace(returnTo.current);
            else if (document.activeElement === document.body || !document.activeElement) focusMain();
          }}
          onEscapeKeyDown={(e) => {
            const target = e.target as HTMLElement | null;
            if (target?.matches?.('.v2-search__input[data-search-clearable="true"]:not(:disabled):not([readonly])')) {
              e.preventDefault();
              return;
            }
            if (!dirty) return;
            e.preventDefault();
            setAsking(true);
          }}
          onPointerDownOutside={(e) => {
            if (alert || !dismissOnBackdrop || dirty) e.preventDefault();
          }}
          onInteractOutside={(e) => {
            if (alert || !dismissOnBackdrop || dirty) e.preventDefault();
          }}
        >
          <div className="v2-modal__panel">
            <div className="v2-modal__head">
              <div className="v2-modal__titles">
                <D.Title className="v2-modal__title">
                  <span id={titleId}>{title}</span>
                </D.Title>
                {description ? <D.Description className="v2-modal__desc">{description}</D.Description> : null}
              </div>
              <IconButton ref={closeRef} label="Close" size="sm" className="v2-close" onClick={() => onCloseRef.current()}>
                <IconClose />
              </IconButton>
            </div>
            {children ? (
              <div
                ref={bodyCallback}
                className="v2-modal__body"
                {...(scrollStop ? { tabIndex: 0, role: 'group', 'aria-labelledby': titleId } : {})}
              >
                {children}
              </div>
            ) : null}
            {footer ? (
              <div ref={footRef} className="v2-modal__foot">
                {footer}
              </div>
            ) : null}
          </div>
          {dirty ? (
            <DiscardDialog
              open={asking && open}
              title={<FormattedMessage id="ui.discard.dialog.title" defaultMessage="Discard changes?" />}
              description={
                <FormattedMessage
                  id="ui.discard.dialog.description"
                  defaultMessage="What you entered in this dialog will be lost."
                />
              }
              leaveLabel={<FormattedMessage id="ui.discard.dialog.leave" defaultMessage="Discard changes" />}
              onKeep={() => setAsking(false)}
              onLeave={() => {
                setAsking(false);
                onCloseRef.current();
              }}
            />
          ) : null}
        </D.Content>
      </D.Portal>
    </D.Root>
  );
}
