import { useEffect, useState, type ReactNode } from 'react';
import { FormattedMessage } from 'react-intl';
import { useOnReconnect, useServerReach } from '../api/connection';
import { Button } from './Button';
import { Callout } from './Card';
import { IconAlert } from './icons';
import { cx } from './cx';

/** How long a card that waited stays quiet after the server is back, if its retry never settles it. */
const SETTLE_MS = 10_000;

/**
 * The console's one load-failure state: "Couldn't load {thing}." (plus an optional detail and note) and a Retry button
 * at the right, centred on the first line however narrow. The sentence breaks evenly when it must, and a detail that
 * doesn't fit beside it starts a line of its own. Numbers that failed to load show as "—" beside it, never as 0.
 * While the server can't be reached, the notice above the page says so once: this is a quiet line without the reason
 * or Retry, and it retries by itself when the server answers again. It stays quiet through that retry, so the reason
 * from before ("can't be reached") never shows once the server answers: until a new reason comes, the card goes, or
 * 10 seconds pass.
 */
export function ErrorState({
  thing,
  detail,
  note,
  onRetry,
  retrying,
  className,
}: {
  /** What failed, as the sentence needs it: "devices", "this configuration". */
  thing: ReactNode;
  /** Why, in a sentence. Not shown while the server can't be reached. */
  detail?: ReactNode;
  /** What the card still shows, kept in the quiet line too: "Showing the last data loaded." */
  note?: ReactNode;
  onRetry?: () => void;
  retrying?: boolean;
  className?: string;
}) {
  const { reachable, backAt } = useServerReach();
  useOnReconnect(onRetry);
  // The reason the card had while it waited, and whether that wait has settled since.
  const [waited, setWaited] = useState<{ detail?: ReactNode; settled: boolean } | null>(null);
  const waiting = !reachable && !!onRetry;
  if (waiting && (!waited || waited.detail !== detail || waited.settled)) setWaited({ detail, settled: false });
  const settling = reachable && !!waited && !waited.settled && waited.detail === detail;
  useEffect(() => {
    if (!settling) return;
    const t = setTimeout(() => setWaited((w) => w && { ...w, settled: true }), Math.max(0, (backAt ?? 0) + SETTLE_MS - Date.now()));
    return () => clearTimeout(t);
  }, [settling, backAt]);
  const tail = note ? <> {note}</> : null;
  // Only a card that can load again waits quietly: one without Retry keeps its reason.
  if (waiting || settling)
    return (
      <Callout tone="info" className={cx('v2-errorstate', className)}>
        <FormattedMessage
          id="errorState.waiting"
          defaultMessage="Couldn’t load {thing}. It loads once the server answers."
          values={{ thing }}
        />
        {tail}
      </Callout>
    );
  return (
    <Callout tone="alert" role="alert" icon={<IconAlert />} className={cx('v2-errorstate', className)}>
      <span className="v2-errorstate__text">
        <span className="v2-errorstate__lead">Couldn’t load {thing}.</span>
        {detail || note ? (
          <>
            {' '}
            <span className="v2-errorstate__detail">
              {detail}
              {detail && note ? ' ' : null}
              {note}
            </span>
          </>
        ) : null}
      </span>
      {onRetry ? (
        <Button size="sm" onClick={onRetry} pending={retrying} pendingLabel="Retrying">
          Retry
        </Button>
      ) : null}
    </Callout>
  );
}
