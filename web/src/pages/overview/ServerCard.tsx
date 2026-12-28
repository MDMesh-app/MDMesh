// The Overview's Server card: live server reachability, moved overview freshness telemetry (updated, next refresh,
// configuration check + manual refresh), and the running supervisor version / update state when available.
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { defineMessage, defineMessages, FormattedMessage, useIntl, type NoMessageValues } from 'react-intl';
import { serverAddress } from '../../api/client';
import { useServerReach } from '../../api/connection';
import type { UpdateStatus } from '../../api/updates';
import type { SyncCheck } from '../../data/fleetHealth';
import { useNow } from '../../data/useNow';
import {
  applyOutcome,
  applyPhaseLabel,
  blockedShort,
  lastCheckError,
  missedSecurityShort,
  outcomeFailed,
  rollbackCardMessages,
  unverifiedRelease,
  upToDate,
  updateOffer,
} from '../../data/updateStatus';
import { UPDATES_HREF } from '../../routes';
import {
  ButtonAnchor,
  ButtonLink,
  Card,
  CardHeader,
  cx,
  IconButton,
  IconCheck,
  IconShield,
  IconSync,
  RelativeTime,
  StatusDot,
  Tooltip,
} from '../../ui';

const SPIN_FLOOR_MS = 850;

const messages = defineMessages<
  Record<
    | 'refreshTip'
    | 'refreshLabel'
    | 'refreshingLabel'
    | 'connected'
    | 'unreachable'
    | 'updatesUnavailable'
    | 'live'
    | 'refreshFailed'
    | 'updated'
    | 'dataFrom'
    | 'nextRefresh'
    | 'nextTry'
    | 'syncCheck'
    | 'checkPending'
    | 'checkComplete'
    | 'checkPartial'
    | 'checkFailed'
    | 'now',
    NoMessageValues
  >
>({
  refreshTip: { id: 'overview.server.refreshTip', defaultMessage: 'Refresh overview now' },
  refreshLabel: { id: 'overview.server.refresh', defaultMessage: 'Refresh overview' },
  refreshingLabel: { id: 'overview.server.refreshing', defaultMessage: 'Refreshing overview' },
  connected: { id: 'overview.server.connected', defaultMessage: 'Connected' },
  unreachable: { id: 'overview.server.unreachable', defaultMessage: 'Server unreachable' },
  updatesUnavailable: { id: 'overview.server.updatesUnavailable', defaultMessage: 'Supervisor status unavailable' },
  live: { id: 'overview.fresh.live', defaultMessage: 'Live', description: 'Overview status: the latest refresh worked' },
  refreshFailed: { id: 'overview.fresh.failed', defaultMessage: 'Refresh failed', description: 'Overview status' },
  updated: { id: 'overview.fresh.updated', defaultMessage: 'Updated', description: 'Freshness row label' },
  dataFrom: {
    id: 'overview.fresh.dataFrom',
    defaultMessage: 'Showing data from',
    description: 'Freshness row, failed: how old the data on screen is',
  },
  nextRefresh: { id: 'overview.fresh.nextRefresh', defaultMessage: 'Next refresh', description: 'Freshness row' },
  nextTry: { id: 'overview.fresh.nextTry', defaultMessage: 'Next try', description: 'Freshness row, failed' },
  syncCheck: { id: 'overview.fresh.check', defaultMessage: 'Configuration check', description: 'Freshness row' },
  checkPending: { id: 'overview.fresh.checkPending', defaultMessage: 'Checking', description: 'Configuration check' },
  checkComplete: { id: 'overview.fresh.checkComplete', defaultMessage: 'Complete', description: 'Configuration check' },
  checkPartial: {
    id: 'overview.fresh.checkPartial',
    defaultMessage: 'Partial',
    description: 'Configuration check: some devices were not checked',
  },
  checkFailed: { id: 'overview.fresh.checkFailed', defaultMessage: 'Couldn’t check', description: 'Configuration check' },
  now: { id: 'overview.fresh.now', defaultMessage: 'Now', description: 'Next refresh: it is due' },
});

const inSeconds = defineMessage<{ seconds: number }>({
  id: 'overview.fresh.inSeconds',
  defaultMessage: 'in {seconds, number}s',
  description: 'Next refresh: in how many seconds',
});

const connectedTo = defineMessage<{ host: string }>({
  id: 'overview.server.connectedTo',
  defaultMessage: 'Connected to {host}',
  description: 'Server card fallback when supervisor status is unavailable',
});

function hostOf(address: string): string {
  try {
    return new URL(address).host;
  } catch {
    return address;
  }
}

function clock(ms: number): string {
  return new Date(ms).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' });
}

/** "in 48s", counting down; "Now" once due. */
function Until({ at }: { at: number }) {
  const intl = useIntl();
  const now = useNow(1000);
  const seconds = Math.ceil((at - now) / 1000);
  const text = seconds > 0 ? intl.formatMessage(inSeconds, { seconds }) : intl.formatMessage(messages.now);
  return <span className="v2-num">{text}</span>;
}

export interface ServerCardProps {
  /** Supervisor update status, or null when the supervisor is unreachable / not installed. */
  status?: UpdateStatus | null;
  loadedAt?: number | null;
  nextAt?: number | null;
  error?: string | null;
  loading?: boolean;
  syncCheck?: SyncCheck;
  onRefresh?: () => void | Promise<void>;
}

/**
 * The Overview's always-visible Server & Freshness card: live server reachability, overview refresh cadence + manual
 * refresh trigger, and supervisor version / update callout when available (with a graceful fallback when supervisor
 * status is unavailable).
 */
export function ServerCard({
  status = null,
  loadedAt = null,
  nextAt = null,
  error = null,
  loading = false,
  syncCheck,
  onRefresh,
}: ServerCardProps) {
  const intl = useIntl();
  const reach = useServerReach();
  const [refreshing, setRefreshing] = useState(false);
  const refreshingRef = useRef(false);
  const mountedRef = useRef(true);
  const timerRef = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      clearTimeout(timerRef.current);
    };
  }, []);

  const spinning = loading || refreshing;
  const triggerRefresh = () => {
    if (!onRefresh || refreshingRef.current) return;
    refreshingRef.current = true;
    setRefreshing(true);
    const floor = new Promise<void>((resolve) => {
      clearTimeout(timerRef.current);
      timerRef.current = setTimeout(resolve, SPIN_FLOOR_MS);
    });
    let req: Promise<unknown>;
    try {
      req = Promise.resolve(onRefresh());
    } catch (e) {
      req = Promise.reject(e);
    }
    void Promise.allSettled([req, floor]).finally(() => {
      refreshingRef.current = false;
      if (mountedRef.current) setRefreshing(false);
    });
  };

  const apply = status?.apply;
  // A Roll back that worked is no failure: the card goes on to what is on offer.
  const outcome = status ? applyOutcome(apply) : null;
  const active = outcome === 'updating' || outcome === 'rollingBack';
  const failed = outcome ? outcomeFailed(outcome) : false;
  const channel = status?.channel ? ` · ${status.channel} channel` : '';

  const offer = status ? updateOffer(status) : null;
  let panel: ReactNode = null;
  if (status && active && apply) {
    panel = (
      <div className="v2-ov-srv__panel">
        <span className="v2-ov-srv__title">
          {outcome === 'rollingBack' ? (
            intl.formatMessage(rollbackCardMessages.running, { version: apply.fromVersion })
          ) : (
            <>Updating to {apply.toVersion}</>
          )}
        </span>
        <span className="v2-ov-srv__line is-warn">
          <StatusDot tone="warn" />
          {applyPhaseLabel(apply.phase)}
        </span>
        <ButtonLink size="sm" to={UPDATES_HREF}>
          View progress
        </ButtonLink>
      </div>
    );
  } else if (status && failed && apply) {
    panel = (
      <div className="v2-ov-srv__panel">
        <span className="v2-ov-srv__title">
          {outcome === 'rollbackFailed'
            ? intl.formatMessage(rollbackCardMessages.failed)
            : outcome === 'updateRolledBack'
              ? 'Update rolled back'
              : 'Update failed'}
        </span>
        {apply.error ? <span className="v2-ov-srv__line is-alert">{apply.error}</span> : null}
        {/* /recovery is served outside the SPA. */}
        <ButtonAnchor size="sm" href="/recovery">
          Open recovery
        </ButtonAnchor>
      </div>
    );
  } else if (status && offer?.kind === 'blocked') {
    // Found but not installable here (the sidebar's card says the same): amber only when it leaves security fixes missing.
    panel = (
      <div className="v2-ov-srv__panel">
        <span className="v2-ov-srv__title">{offer.latest} can&rsquo;t be installed here</span>
        <span className={cx('v2-ov-srv__line v2-ov-srv__line--long', offer.missed.length > 0 && 'is-warn')}>
          {offer.missed.length > 0 ? (
            <span className="v2-ov-srv__icon" aria-hidden="true">
              <IconShield size={14} />
            </span>
          ) : null}
          <span>{blockedShort(status, offer.missed)}</span>
        </span>
        <ButtonLink size="sm" to={UPDATES_HREF}>
          See why
        </ButtonLink>
      </div>
    );
  } else if (status && offer) {
    // An update that skips security releases (verified manifest only) says so in amber, as the sidebar card does.
    const missed = offer.missed;
    panel = (
      <div className="v2-ov-srv__panel">
        <span className="v2-ov-srv__title">{offer.latest} is available</span>
        {missed.length > 0 ? (
          <span className="v2-ov-srv__line v2-ov-srv__line--long is-warn">
            <span className="v2-ov-srv__icon" aria-hidden="true">
              <IconShield size={14} />
            </span>
            <span>{missedSecurityShort(missed)}</span>
          </span>
        ) : status.verified ? (
          <span className="v2-ov-srv__line is-ok">
            <IconCheck size={14} />
            Signature verified{channel}
          </span>
        ) : (
          <span className="v2-ov-srv__line is-warn">
            <StatusDot tone="warn" />
            Signature not verified{channel}
          </span>
        )}
        <ButtonLink size="sm" to={UPDATES_HREF}>
          Review update
        </ButtonLink>
      </div>
    );
  }

  const host = hostOf(serverAddress());
  const refreshFailed = !!error;
  const dotTone = !reach.reachable || refreshFailed ? 'alert' : 'ok';
  const showTelemetry = loadedAt !== null || nextAt !== null || refreshFailed;
  const checkText = syncCheck
    ? {
        pending: messages.checkPending,
        complete: messages.checkComplete,
        partial: messages.checkPartial,
        failed: messages.checkFailed,
      }[syncCheck]
    : null;

  return (
    <Card gap={12} aria-labelledby="v2-ov-srv" className="v2-ov-srv">
      <CardHeader
        title="Server"
        titleId="v2-ov-srv"
        actions={
          onRefresh ? (
            <Tooltip content={intl.formatMessage(messages.refreshTip)}>
              <IconButton
                size="sm"
                label={intl.formatMessage(spinning ? messages.refreshingLabel : messages.refreshLabel)}
                pending={spinning}
                aria-busy={spinning || undefined}
                onClick={triggerRefresh}
              >
                <IconSync size={14} />
              </IconButton>
            </Tooltip>
          ) : null
        }
      />
      <div className="v2-ov-srv__run">
        <StatusDot tone={dotTone} size={8} />
        {!reach.reachable ? (
          <span>{intl.formatMessage(messages.unreachable)}</span>
        ) : status ? (
          <span>Running {status.current}</span>
        ) : (
          <Tooltip content={host}>
            <span className="v2-ov-srv__hostline">
              {host ? intl.formatMessage(connectedTo, { host }) : intl.formatMessage(messages.connected)}
            </span>
          </Tooltip>
        )}
      </div>
      {status ? (
        panel ??
        // A newer release that didn't verify comes with the check's error too: the more specific line first.
        (unverifiedRelease(status) ? (
          <span className="v2-ov-srv__meta">
            {status.latest} was found, but its signature couldn&rsquo;t be verified.
          </span>
        ) : lastCheckError(status) ? (
          <span className="v2-ov-srv__meta">The last update check failed.</span>
        ) : upToDate(status) ? (
          <span className="v2-ov-srv__meta">
            Up to date{channel}
            {status.checkedAt ? (
              <>
                {' · '}
                <RelativeTime value={status.checkedAt} style="long" prefix="checked " />
              </>
            ) : null}
          </span>
        ) : null)
      ) : (
        <span className="v2-ov-srv__meta">{intl.formatMessage(messages.updatesUnavailable)}</span>
      )}
      {showTelemetry ? (
        <dl className="v2-ov-srv__facts" aria-label={intl.formatMessage(refreshFailed ? messages.refreshFailed : messages.live)}>
          {refreshFailed ? (
            <div className="v2-ov-srv__fact">
              <dt>{intl.formatMessage(messages.updated)}</dt>
              <dd className="is-alert">{intl.formatMessage(messages.refreshFailed)}</dd>
            </div>
          ) : null}
          {loadedAt !== null ? (
            <div className="v2-ov-srv__fact">
              <dt>{intl.formatMessage(refreshFailed ? messages.dataFrom : messages.updated)}</dt>
              <dd>
                {refreshFailed ? (
                  <RelativeTime value={loadedAt} seconds />
                ) : (
                  <FormattedMessage
                    id="overview.fresh.updatedWithClock"
                    defaultMessage="{relative} · {clock}"
                    values={{ relative: <RelativeTime value={loadedAt} seconds />, clock: clock(loadedAt) }}
                  />
                )}
              </dd>
            </div>
          ) : null}
          {nextAt !== null ? (
            <div className="v2-ov-srv__fact">
              <dt>{intl.formatMessage(refreshFailed ? messages.nextTry : messages.nextRefresh)}</dt>
              <dd>
                <Until at={nextAt} />
              </dd>
            </div>
          ) : null}
          {!refreshFailed && checkText ? (
            <div className="v2-ov-srv__fact">
              <dt>{intl.formatMessage(messages.syncCheck)}</dt>
              <dd>{intl.formatMessage(checkText)}</dd>
            </div>
          ) : null}
        </dl>
      ) : null}
    </Card>
  );
}
