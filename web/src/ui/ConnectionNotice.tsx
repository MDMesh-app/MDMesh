import { FormattedMessage } from 'react-intl';
import { useServerReach } from '../api/connection';
import { applyRunning, useSupervisor } from '../data/useSupervisor';
import { Notice } from './Card';
import { IconAlert } from './icons';
import { RelativeTime } from './RelativeTime';

/**
 * The console's one "can't reach the server" (api/connection.ts), above the page, so cards don't each report it.
 * Cards that couldn't load wait and load again on their own once the server answers (ErrorState). Hidden while an
 * update is applying: the server restarts then, and the sidebar's update card already says so.
 */
export function ConnectionNotice() {
  const { reachable, lastAnswerAt } = useServerReach();
  const { status } = useSupervisor();
  if (reachable || applyRunning(status)) return null;
  return (
    <div role="alert">
      <Notice tone="warn" icon={<IconAlert size={16} />}>
        {/* The body's first line is a flex box, which drops the spaces around the time: one span keeps them. */}
        <span>
          <span>
            <FormattedMessage id="connection.down" defaultMessage="Can’t reach the server." />{' '}
            {lastAnswerAt !== null ? (
              <>
                <FormattedMessage
                  id="connection.down.since"
                  defaultMessage="It last answered {when}."
                  values={{ when: <RelativeTime value={lastAnswerAt} style="long" /> }}
                />{' '}
              </>
            ) : null}
            <FormattedMessage id="connection.down.retry" defaultMessage="The console keeps trying." />
          </span>
        </span>
      </Notice>
    </div>
  );
}
