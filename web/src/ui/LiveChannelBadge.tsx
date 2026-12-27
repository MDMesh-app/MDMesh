import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import { cx } from './cx';
import { StatusDot, type StatusShape, type StatusTone } from './Status';
import { Toggletip } from './Toggletip';
import './LiveChannelBadge.css';

export interface LiveChannelBadgeProps {
  /** Whether the device holds an open wake WebSocket right now (`DeviceState.wsConnected`). Absent on older servers. */
  wsConnected?: boolean;
  /** Last reported connection mode (`'adaptive'`, `'alwaysOn'`, or absent). */
  powerMode?: string | null;
  /** True when the device is intentionally outside its configured check-in window. */
  outsideSchedule?: boolean;
  /** `'pill'` fits inspector/header bands; `'inline'` fits dense key-value rail rows. */
  variant?: 'pill' | 'inline';
  className?: string;
}

type ChannelState = 'live' | 'scheduledQuiet' | 'noLiveChannel' | 'adaptive' | 'polling';

const messages = defineMessages<
  Record<
    | 'live'
    | 'liveTip'
    | 'scheduledQuiet'
    | 'scheduledQuietTip'
    | 'noLiveChannel'
    | 'noLiveChannelTip'
    | 'adaptive'
    | 'adaptiveTip'
    | 'polling'
    | 'pollingTip',
    NoMessageValues
  >
>({
  live: { id: 'ui.liveChannel.live', defaultMessage: 'Live' },
  liveTip: {
    id: 'ui.liveChannel.liveTip',
    defaultMessage: 'Wake channel connected — commands arrive immediately.',
  },
  scheduledQuiet: { id: 'ui.liveChannel.scheduledQuiet', defaultMessage: 'Scheduled quiet' },
  scheduledQuietTip: {
    id: 'ui.liveChannel.scheduledQuietTip',
    defaultMessage: 'Outside check-in window — wakes at next scheduled opening.',
  },
  noLiveChannel: { id: 'ui.liveChannel.noLiveChannel', defaultMessage: 'No live channel' },
  noLiveChannelTip: {
    id: 'ui.liveChannel.noLiveChannelTip',
    defaultMessage: 'Always-on is set, but no WebSocket is open. If persistent, verify proxy WebSocket forwarding for /agent/ws/.',
  },
  adaptive: { id: 'ui.liveChannel.adaptive', defaultMessage: 'Checks in ~10m' },
  adaptiveTip: {
    id: 'ui.liveChannel.adaptiveTip',
    defaultMessage: 'Battery-saver holds the live channel only while screen is on or charging.',
  },
  polling: { id: 'ui.liveChannel.polling', defaultMessage: 'Polling' },
  pollingTip: {
    id: 'ui.liveChannel.pollingTip',
    defaultMessage: 'No live wake channel open — commands arrive at the next check-in.',
  },
});

const CHANNEL_STYLE: Record<ChannelState, { tone: StatusTone; shape: StatusShape }> = {
  live: { tone: 'ok', shape: 'circle' },
  scheduledQuiet: { tone: 'idle', shape: 'ring' },
  noLiveChannel: { tone: 'warn', shape: 'diamond' },
  adaptive: { tone: 'idle', shape: 'ring' },
  polling: { tone: 'idle', shape: 'ring' },
};

function resolveChannelState(
  wsConnected: boolean | undefined,
  powerMode: string | null | undefined,
  outsideSchedule: boolean | undefined,
): ChannelState | null {
  if (wsConnected === true) return 'live';
  if (outsideSchedule) return 'scheduledQuiet';
  if (wsConnected !== false) return null;
  if (powerMode === 'alwaysOn') return 'noLiveChannel';
  if (powerMode === 'adaptive') return 'adaptive';
  return 'polling';
}

/**
 * Live WebSocket wake-channel reachability indicator. Renders nothing when `wsConnected` is absent (older server or
 * state not yet loaded) so the console never guesses. Uses `StatusDot` (shape + colour) inside `Toggletip` (hover,
 * tap, keyboard focus, and `aria-describedby` for screen readers).
 */
export function LiveChannelBadge({
  wsConnected,
  powerMode,
  outsideSchedule,
  variant = 'pill',
  className,
}: LiveChannelBadgeProps) {
  const intl = useIntl();
  const state = resolveChannelState(wsConnected, powerMode, outsideSchedule);
  if (state === null) return null;

  const { tone, shape } = CHANNEL_STYLE[state];
  const label = intl.formatMessage(messages[state]);
  const tip = intl.formatMessage(messages[`${state}Tip`]);

  return (
    <Toggletip
      hover
      content={tip}
      className={cx('v2-livechan', `v2-livechan--${variant}`, `v2-livechan--${tone}`, className)}
    >
      <StatusDot tone={tone} shape={shape} size={variant === 'inline' ? 6 : 7} />
      <span>{label}</span>
    </Toggletip>
  );
}
