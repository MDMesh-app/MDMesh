import type { ReactNode } from 'react';
import { FormattedMessage } from 'react-intl';
import { useOnReconnect, useServerReach } from '../api/connection';
import { Button } from './Button';
import { Callout } from './Card';
import { IconAlert } from './icons';
import { cx } from './cx';

/**
 * The console's one load-failure state: "Couldn't load {thing}." (plus an optional detail) and a Retry button at the
 * right. Numbers that failed to load show as "—" beside it, never as 0. While the server can't be reached, the notice
 * above the page says so once: this is a quiet line without the reason or Retry, and it retries by itself when the
 * server answers again.
 */
export function ErrorState({
  thing,
  detail,
  onRetry,
  retrying,
  className,
}: {
  /** What failed, as the sentence needs it: "devices", "this configuration". */
  thing: ReactNode;
  detail?: ReactNode;
  onRetry?: () => void;
  retrying?: boolean;
  className?: string;
}) {
  const { reachable } = useServerReach();
  useOnReconnect(onRetry);
  // Only a card that can load again waits quietly: one without Retry keeps its reason.
  if (!reachable && onRetry)
    return (
      <Callout tone="info" className={cx('v2-errorstate', className)}>
        <FormattedMessage
          id="errorState.waiting"
          defaultMessage="Couldn’t load {thing}. It loads once the server answers."
          values={{ thing }}
        />
      </Callout>
    );
  return (
    <Callout tone="alert" role="alert" icon={<IconAlert />} className={cx('v2-errorstate', className)}>
      <span className="v2-errorstate__text">
        Couldn’t load {thing}.{detail ? <> {detail}</> : null}
      </span>
      {onRetry ? (
        <Button size="sm" onClick={onRetry} pending={retrying} pendingLabel="Retrying">
          Retry
        </Button>
      ) : null}
    </Callout>
  );
}
