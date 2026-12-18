// The Overview's freshness pill, beside its title: "Live" with a dot that dims as the data ages, or "Refresh failed".
// Pointing at it, a tap, a click, Enter or Space opens a card of what the page knows about its last load (Toggletip).
import { useState, type CSSProperties, type ReactNode } from 'react';
import { defineMessage, defineMessages, useIntl } from 'react-intl';
import type { SyncCheck } from '../../data/fleetHealth';
import { useNow } from '../../data/useNow';
import { RelativeTime, StatusDot, Toggletip } from '../../ui';
import { cx } from '../../ui/cx';
import './Freshness.css';

const m = defineMessages({
  live: { id: 'overview.fresh.live', defaultMessage: 'Live', description: 'Overview pill: the latest refresh worked' },
  failed: { id: 'overview.fresh.failed', defaultMessage: 'Refresh failed', description: 'Overview pill' },
  updated: { id: 'overview.fresh.updated', defaultMessage: 'Updated', description: 'Freshness card row label' },
  nextRefresh: { id: 'overview.fresh.nextRefresh', defaultMessage: 'Next refresh', description: 'Freshness card row' },
  nextTry: { id: 'overview.fresh.nextTry', defaultMessage: 'Next try', description: 'Freshness card row, failed' },
  devices: { id: 'overview.fresh.devices', defaultMessage: 'Devices', description: 'Freshness card row label' },
  check: { id: 'overview.fresh.check', defaultMessage: 'Configuration check', description: 'Freshness card row' },
  checkPending: { id: 'overview.fresh.checkPending', defaultMessage: 'Checking', description: 'Configuration check' },
  checkComplete: { id: 'overview.fresh.checkComplete', defaultMessage: 'Complete', description: 'Configuration check' },
  checkPartial: {
    id: 'overview.fresh.checkPartial',
    defaultMessage: 'Partial',
    description: 'Configuration check: some devices were not checked (too many, or a check failed)',
  },
  checkFailed: {
    id: 'overview.fresh.checkFailed',
    defaultMessage: 'Couldn’t check',
    description: 'Configuration check',
  },
  error: { id: 'overview.fresh.error', defaultMessage: 'Error', description: 'Freshness card row, failed' },
  dataFrom: {
    id: 'overview.fresh.dataFrom',
    defaultMessage: 'Showing data from',
    description: 'Freshness card row, failed: how old the data on screen is',
  },
  now: { id: 'overview.fresh.now', defaultMessage: 'Now', description: 'Next refresh: it is due' },
});
const devicesLive = defineMessage<{ loaded: number; online: number }>({
  id: 'overview.fresh.devicesLive',
  defaultMessage: '{loaded, number} loaded, {online, number} online',
  description: 'Freshness card: devices in the last load, and how many of them are online',
});
const devicesFailed = defineMessage<{ loaded: number }>({
  id: 'overview.fresh.devicesFailed',
  defaultMessage: '{loaded, number}, from that load',
  description: 'Freshness card, failed: the devices on screen come from the last good load',
});
const inSeconds = defineMessage<{ seconds: number }>({
  id: 'overview.fresh.inSeconds',
  defaultMessage: 'in {seconds, number}s',
  description: 'Next refresh: in how many seconds',
});

/**
 * The dot's fade, as CSS animation timing, for data loaded at `loadedAt` whose next refresh is due at `nextAt`, seen at
 * `now`. The keyframes (Freshness.css) run over twice the wait: full when loaded, dimmer when the refresh is due, and
 * dimmest when it is a whole wait overdue. The negative delay starts the fade as old as the data already is.
 */
export function fadeTiming(loadedAt: number, nextAt: number, now: number): { duration: number; delay: number } {
  const duration = 2 * Math.max(nextAt - loadedAt, 1000);
  return { duration, delay: 0 - Math.min(Math.max(now - loadedAt, 0), duration) };
}

/** The live dot, mounted afresh for each load (keyed by it), so each refresh brings it back to full. */
function FadingDot({ loadedAt, nextAt }: { loadedAt: number; nextAt: number }) {
  const [t] = useState(() => fadeTiming(loadedAt, nextAt, Date.now()));
  const style = { '--fade-dur': `${t.duration}ms`, '--fade-delay': `${t.delay}ms` } as CSSProperties;
  return (
    <span className="v2-ov-fresh__fade" style={style}>
      <StatusDot tone="ok" size={7} />
    </span>
  );
}

/** "in 48s", counting down; "Now" once due (a refresh under way, or a hidden tab's return). */
function Until({ at }: { at: number }) {
  const intl = useIntl();
  const now = useNow(1000);
  const seconds = Math.ceil((at - now) / 1000);
  const text = seconds > 0 ? intl.formatMessage(inSeconds, { seconds }) : intl.formatMessage(m.now);
  return <span className="v2-num">{text}</span>;
}

function clock(ms: number): string {
  return new Date(ms).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' });
}

export interface FreshnessProps {
  loadedAt: number | null;
  nextAt: number | null;
  /** The last refresh's error; null when it worked. */
  error: string | null;
  /** Devices in the last good load, and how many of them are online. */
  loaded: number;
  online: number;
  syncCheck: SyncCheck;
}

export function Freshness({ loadedAt, nextAt, error, loaded, online, syncCheck }: FreshnessProps) {
  const intl = useIntl();
  if (loadedAt === null && !error) return null;
  const failed = !!error;
  const checkText = {
    pending: m.checkPending,
    complete: m.checkComplete,
    partial: m.checkPartial,
    failed: m.checkFailed,
  }[syncCheck];
  const rows: [string, ReactNode][] = [];
  const row = (label: (typeof m)[keyof typeof m], value: ReactNode) =>
    rows.push([intl.formatMessage(label), value]);
  if (failed) {
    row(m.error, error);
    if (loadedAt !== null) row(m.dataFrom, <RelativeTime value={loadedAt} seconds />);
    if (nextAt !== null) row(m.nextTry, <Until at={nextAt} />);
    if (loadedAt !== null) row(m.devices, intl.formatMessage(devicesFailed, { loaded }));
  } else if (loadedAt !== null) {
    row(
      m.updated,
      <>
        <RelativeTime value={loadedAt} seconds /> · {clock(loadedAt)}
      </>,
    );
    if (nextAt !== null) row(m.nextRefresh, <Until at={nextAt} />);
    row(m.devices, intl.formatMessage(devicesLive, { loaded, online }));
    row(m.check, intl.formatMessage(checkText));
  }
  const card = (
    <dl className="v2-ov-fresh__card">
      {rows.map(([k, v]) => (
        <div key={k} className="v2-ov-fresh__row">
          <dt>{k}</dt>
          <dd>{v}</dd>
        </div>
      ))}
    </dl>
  );
  return (
    <Toggletip className="v2-ov-fresh" content={card} hover>
      <span className={cx('v2-spill', failed ? 'v2-spill--alert' : 'v2-spill--ok')}>
        {failed || loadedAt === null || nextAt === null ? (
          <StatusDot tone={failed ? 'alert' : 'ok'} size={7} />
        ) : (
          <FadingDot key={loadedAt} loadedAt={loadedAt} nextAt={nextAt} />
        )}
        {intl.formatMessage(failed ? m.failed : m.live)}
      </span>
    </Toggletip>
  );
}
