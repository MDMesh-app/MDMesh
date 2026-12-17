import { FormattedMessage } from 'react-intl';
import { useServerReach } from '../api/connection';
import { applyRunning, useSupervisor } from '../data/useSupervisor';
import { Notice } from './Card';
import { IconAlert } from './icons';
import { RelativeTime } from './RelativeTime';

/**
 * The console's one "can't reach the server" (api/connection.ts), above the page, so cards don't each report it.
 * Cards that couldn't load wait and load again on their own once the server answers (ErrorState). Hidden while an
 * update is applying: the server restarts then, and the sidebar's update card already says so. A screen reader hears
 * it once, politely, from a live region that is always there (a region added with its text is often not read); the
 * notice itself isn't live, so its ticking time doesn't read the sentence out again.
 */
export function ConnectionNotice() {
  const { reachable, lastAnswerAt } = useServerReach();
  const { status } = useSupervisor();
  const down = !reachable && !applyRunning(status);
  const said = <FormattedMessage id="connection.down" defaultMessage="Can’t reach the server." />;
  const trying = <FormattedMessage id="connection.down.retry" defaultMessage="The console keeps trying." />;
  return (
    <>
      <div aria-live="polite" className="v2-visually-hidden">
        {down ? (
          <>
            {said} {trying}
          </>
        ) : null}
      </div>
      {down ? (
        <Notice tone="warn" icon={<IconAlert size={16} />}>
          {/* The body's first line is a flex box, which drops the spaces around the time: one span keeps them. */}
          <span>
            <span>
              {said}{' '}
              {lastAnswerAt !== null ? (
                <>
                  <FormattedMessage
                    id="connection.down.since"
                    defaultMessage="It last answered {when}."
                    values={{ when: <RelativeTime value={lastAnswerAt} style="long" /> }}
                  />{' '}
                </>
              ) : null}
              {trying}
            </span>
          </span>
        </Notice>
      ) : null}
    </>
  );
}
