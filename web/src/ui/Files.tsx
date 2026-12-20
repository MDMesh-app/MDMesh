import { useEffect, useId, useRef, useState, type DragEvent, type ReactNode, type Ref } from 'react';
import { defineMessages, useIntl } from 'react-intl';
import { Button } from './Button';
import { IconUpload } from './icons';
import { cx } from './cx';
import './Files.css';

export interface FileDropZoneProps {
  /** Called with the chosen or dropped file. */
  onFile: (file: File) => void;
  /** `accept` for the file input (".apk,.apks,.xapk,.apkm,.zip"). */
  accept?: string;
  title?: ReactNode;
  /** Line under the title ("APK or split bundle, up to 500 MB"). */
  hint?: ReactNode;
  buttonLabel?: string;
  disabled?: boolean;
  /** Upload in progress: shows `busyLabel` and blocks input. */
  busy?: boolean;
  busyLabel?: ReactNode;
  /** While busy: the fraction of the file sent so far (0 to 1), shown as a percentage after `busyLabel`. */
  progress?: number;
  /** While busy: the zone's button becomes Cancel and calls this. */
  onCancel?: () => void;
  /** Why the form needs a file, under the hint (a submit with none chosen). */
  error?: ReactNode;
  /** The Choose button, for a form that moves focus to it with `error`. */
  buttonRef?: Ref<HTMLButtonElement>;
  /**
   * Once a file is read: what shows in place of the empty zone (a FileReadPanel). It stays a drop target, and
   * `choose` opens the same file picker, for its "Choose another file" button.
   */
  result?: (choose: () => void) => ReactNode;
  className?: string;
}

const messages = defineMessages({
  cancel: { id: 'ui.fileDrop.cancel', defaultMessage: 'Cancel' },
});

/**
 * Drop zone for the Custom APK flow: the "file read" panel in its empty state (hairline dashed border on the sunken
 * fill, control radius, the 40px tile) with a real button (the zone is not a keyboard trap: the button opens the
 * file picker; dropping is a pointer shortcut).
 */
export function FileDropZone({
  onFile,
  accept,
  title = 'Drop a file here, or choose one',
  hint,
  buttonLabel = 'Choose a file',
  disabled,
  busy,
  busyLabel = 'Reading the file…',
  progress,
  onCancel,
  error,
  buttonRef,
  result,
  className,
}: FileDropZoneProps) {
  const intl = useIntl();
  const input = useRef<HTMLInputElement>(null);
  const zone = useRef<HTMLDivElement>(null);
  const [over, setOver] = useState(false);
  const hintId = useId();
  const errorId = useId();
  const off = disabled || busy;
  const cancellable = !!busy && !!onCancel;
  const choose = () => {
    if (!off) input.current?.click();
  };
  const showResult = !!result && !busy;
  /**
   * Keyboard focus follows the file: choosing one replaces the focused button (busy, then the result panel), which
   * would drop focus to <body>. While that is under way, focus is kept on the zone's button, and once the read
   * finishes it moves to the result's first control ("Choose another file"). Only when focus was in the zone.
   */
  const keepFocus = useRef(false);
  const take = (f: File) => {
    keepFocus.current = !!zone.current?.contains(document.activeElement);
    onFile(f);
  };
  useEffect(() => {
    if (!keepFocus.current || !zone.current) return;
    const active = document.activeElement;
    // The user moved on (clicked or tabbed elsewhere): leave focus alone.
    if (active && active !== document.body && !zone.current.contains(active)) {
      keepFocus.current = false;
      return;
    }
    const target = zone.current.querySelector<HTMLElement>('button, a[href], input:not([type="file"]), select, textarea');
    target?.focus();
    if (!busy) keepFocus.current = false;
  }, [busy, showResult]);

  const drop = {
    onDragOver: (e: DragEvent<HTMLDivElement>) => {
      e.preventDefault();
      if (!off) setOver(true);
    },
    onDragLeave: () => setOver(false),
    onDrop: (e: DragEvent<HTMLDivElement>) => {
      e.preventDefault();
      setOver(false);
      if (off) return;
      const f = e.dataTransfer.files?.[0];
      if (f) take(f);
    },
  };
  const picker = (
    <input
      ref={input}
      type="file"
      accept={accept}
      hidden
      tabIndex={-1}
      onChange={(e) => {
        const f = e.target.files?.[0];
        if (f) take(f);
        e.target.value = '';
      }}
    />
  );

  // Announces "Reading app.apk", without the percentage, which would be read out at every step. Keyed and in both
  // layouts, so it stays the same node (the root div is reused) when a file chosen from the result panel turns it back
  // into the busy zone.
  const live = (
    <span key="live" className="v2-visually-hidden" aria-live="polite">
      {busy ? busyLabel : ''}
    </span>
  );

  if (result && showResult) {
    return (
      <div ref={zone} className={cx('v2-dropresult', over && 'is-over', className)} {...drop}>
        {result(choose)}
        {picker}
        {live}
      </div>
    );
  }

  return (
    <div
      ref={zone}
      className={cx('v2-drop', over && 'is-over', off && !cancellable && 'is-disabled', className)}
      {...drop}
    >
      <span className="v2-filepanel__tile" aria-hidden="true">
        <IconUpload size={20} />
      </span>
      <span className="v2-filepanel__text">
        <span className="v2-drop__title">
          {busy ? busyLabel : title}
          {busy && progress !== undefined ? (
            <span className="v2-drop__progress">{intl.formatNumber(progress, { style: 'percent' })}</span>
          ) : null}
        </span>
        {hint ? (
          <span id={hintId} className="v2-drop__hint">
            {hint}
          </span>
        ) : null}
        {error && !busy ? (
          <span id={errorId} className="v2-field__error">
            {error}
          </span>
        ) : null}
      </span>
      {/* aria-disabled while busy (not disabled): a disabled button would drop keyboard focus to <body>. The same
          button is Cancel while that can stop it. */}
      {cancellable ? (
        <Button onClick={onCancel}>{intl.formatMessage(messages.cancel)}</Button>
      ) : (
        <Button
          ref={buttonRef}
          disabled={disabled}
          aria-disabled={busy || undefined}
          aria-describedby={[hint && hintId, error && !busy && errorId].filter(Boolean).join(' ') || undefined}
          onClick={choose}
        >
          {buttonLabel}
        </Button>
      )}
      {picker}
      {live}
    </div>
  );
}

export interface FileReadPanelProps {
  /** File name (mono 500). */
  name: ReactNode;
  /** "Read successfully · split bundle with 3 parts · 41.0 MB" (meta size, ink of the tone). */
  detail: ReactNode;
  /** `ok` or `alert` (the file could not be read). */
  tone?: 'ok' | 'alert';
  /** "Choose another file". */
  action?: ReactNode;
  /** The detail's id, for the action to point at (an alert panel's reason). */
  detailId?: string;
  className?: string;
}

/** Custom APK "file read" panel: hairline dashed ok-line on ok-wash, control radius, a 40px file tile. */
export function FileReadPanel({ name, detail, tone = 'ok', action, detailId, className }: FileReadPanelProps) {
  return (
    <div className={cx('v2-filepanel', `is-${tone}`, className)} role={tone === 'alert' ? 'alert' : 'status'}>
      <span className="v2-filepanel__tile" aria-hidden="true">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinejoin="round">
          <path d="M6 2.5h8l4 4V21.5H6z" />
          <path d="M14 2.5v4h4" />
          <rect className="v2-filepanel__bar" x="8.5" y="11" width="7" height="2.5" rx="0.6" stroke="none" />
          <rect className="v2-filepanel__bar" x="8.5" y="15" width="7" height="2.5" rx="0.6" stroke="none" />
        </svg>
      </span>
      <span className="v2-filepanel__text">
        <span className="v2-filepanel__name">{name}</span>
        <span id={detailId} className="v2-filepanel__detail">
          {detail}
        </span>
      </span>
      {action}
    </div>
  );
}
