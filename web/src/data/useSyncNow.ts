// Sync now: wake a device so it checks in now (forceSync). The server answers whether the wake reaches it and queues
// nothing (AgentAdminResource.forceSync), so all a list can show is the request in flight. A device's page follows
// the device too, through what its own poll already reads: its check-in (DeviceState.updatedAt, written on every
// check-in that reports state) and its configuration status.

import { useEffect, useRef, useState } from 'react';
import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import { forceSync, type Reach } from '../api/commands';
import { isApplying, type ConfigStatus } from '../api/configSync';
import { apiErrorText } from '../api/errorText';
import { useToast } from '../ui/toast';
import { notConnected } from './presence';

/** How long a device's page waits for the woken device to check in, and then for it to apply a configuration. */
export const SYNC_WAIT_MS = 60_000;
/** How long "Checked in" stays on the button. */
export const CHECKED_IN_MS = 1_500;
/** When the page looks again in a wait (a woken device checks in within a second or two), and again before giving up. */
const EARLY_LOOK_MS = 2_000;

/** Where a sync from a device's page is: the request, the wait for the check-in, its tick, the configuration. */
export type SyncStage = 'sending' | 'waiting' | 'checkedIn' | 'applying';
export const SYNC_STAGES: readonly SyncStage[] = ['sending', 'waiting', 'checkedIn', 'applying'];

type Plain = 'now' | 'requested' | 'failed' | 'noCheckIn' | SyncStage;
const messages = defineMessages<Record<'requestedBody' | 'noCheckInBody', { number: string }> & Record<Plain, NoMessageValues>>({
  now: { id: 'device.sync.now', defaultMessage: 'Sync now' },
  requested: { id: 'device.sync.requested', defaultMessage: 'Sync requested' },
  requestedBody: { id: 'device.sync.requestedBody', defaultMessage: '{number} checks in now.' },
  failed: { id: 'device.sync.failed', defaultMessage: 'Sync failed' },
  noCheckIn: { id: 'device.sync.noCheckIn', defaultMessage: 'No check-in yet' },
  noCheckInBody: {
    id: 'device.sync.noCheckInBody',
    defaultMessage: '{number} didn’t check in within a minute. It syncs at its next check-in.',
  },
  sending: { id: 'device.sync.stage.sending', defaultMessage: 'Sending' },
  waiting: { id: 'device.sync.stage.waiting', defaultMessage: 'Waiting' },
  checkedIn: { id: 'device.sync.stage.checkedIn', defaultMessage: 'Checked in' },
  applying: { id: 'device.sync.stage.applying', defaultMessage: 'Applying' },
});

export interface SyncNow {
  /** Whether a sync request for this device is in flight. */
  sending: (number: string) => boolean;
  /**
   * Wake the device. Toasts the outcome in the same words on every page: not connected, failed, or requested (not
   * when `followed` and the wake reaches the device: the page shows what happens next itself). Resolves to the
   * server's answer, or null when it failed.
   */
  sync: (number: string, options?: { followed?: boolean }) => Promise<Reach | null>;
}

export function useSyncNow(): SyncNow {
  const intl = useIntl();
  const toast = useToast();
  const [inFlight, setInFlight] = useState<ReadonlySet<string>>(new Set());

  const sync = async (number: string, options?: { followed?: boolean }) => {
    setInFlight((s) => new Set(s).add(number));
    try {
      const reach = await forceSync(number);
      if (reach.connected === false) toast.push('warn', ...notConnected(intl, number, 'sync', reach.powerMode));
      else if (!(options?.followed && reach.connected))
        toast.push('ok', intl.formatMessage(messages.requested), intl.formatMessage(messages.requestedBody, { number }));
      return reach;
    } catch (e) {
      toast.push('err', intl.formatMessage(messages.failed), apiErrorText(e));
      return null;
    } finally {
      setInFlight((s) => {
        const next = new Set(s);
        next.delete(number);
        return next;
      });
    }
  };

  return { sending: (number) => inFlight.has(number), sync };
}

/** What a device's page has read about the device (from its own poll). */
export interface SyncSeen {
  /** The state poll has answered once. */
  loaded: boolean;
  /** When the device last checked in with its state (server time), or null before its first. */
  updatedAt: number | null | undefined;
  config: ConfigStatus | null;
}

export interface SyncProgress {
  stage: SyncStage | null;
  /** The button's label: the stage in words, or Sync now at rest. */
  label: (stage: SyncStage | null) => string;
  start: () => Promise<void>;
}

/**
 * Sync now on a device's page: sends the wake, then (when the device holds a connection) waits for its check-in,
 * shows "Checked in", and "Applying" while a configuration it was sent is pending. Each wait gives up after
 * [SYNC_WAIT_MS]; the check-in's after one more look, with a toast. `kick` runs the page's poll now.
 */
export function useSyncProgress(number: string | undefined, seen: SyncSeen, kick: () => void): SyncProgress {
  const intl = useIntl();
  const toast = useToast();
  const { sync } = useSyncNow();
  const [stage, setStage] = useState<SyncStage | null>(null);
  // The check-in the page had seen at the click: a later one is the device's answer. Server times compared with each
  // other, so the browser's clock doesn't matter. undefined: the state hadn't loaded, so the first one read is it.
  const before = useRef<number | null | undefined>(undefined);
  const seq = useRef(0);

  useEffect(() => {
    seq.current++;
    setStage(null);
  }, [number]);

  async function start() {
    if (!number) return;
    const mine = ++seq.current;
    before.current = seen.loaded ? (seen.updatedAt ?? null) : undefined;
    setStage('sending');
    const reach = await sync(number, { followed: true });
    if (mine !== seq.current) return;
    kick();
    // Only a wake that reaches the device has a check-in to wait for. Not connected: the toast says it syncs at its
    // next check-in. A server too old to say: the "Sync requested" toast, as before.
    setStage(reach?.connected ? 'waiting' : null);
  }

  const { loaded, updatedAt, config } = seen;
  useEffect(() => {
    if (stage !== 'waiting' || !loaded) return;
    if (before.current === undefined) {
      before.current = updatedAt ?? null;
      return;
    }
    if (updatedAt != null && (before.current == null || updatedAt > before.current)) setStage('checkedIn');
  }, [stage, loaded, updatedAt]);

  const applying = isApplying(config);
  const applyingNow = useRef(applying);
  applyingNow.current = applying;
  useEffect(() => {
    if (stage === 'applying' && !applying) setStage(null);
  }, [stage, applying]);

  useEffect(() => {
    if (!stage || stage === 'sending' || !number) return;
    const timers: ReturnType<typeof setTimeout>[] = [];
    if (stage === 'waiting') {
      timers.push(setTimeout(kick, EARLY_LOOK_MS));
      // At the minute, one more look before saying there was no check-in: a hidden tab stops polling, so what the page
      // last read can be older than the device's answer. A check-in that look finds ends this wait, and these timers.
      timers.push(setTimeout(kick, SYNC_WAIT_MS));
      timers.push(
        setTimeout(() => {
          setStage(null);
          toast.push('warn', intl.formatMessage(messages.noCheckIn), intl.formatMessage(messages.noCheckInBody, { number }));
        }, SYNC_WAIT_MS + EARLY_LOOK_MS),
      );
    } else if (stage === 'checkedIn') {
      // Then "Applying" while the configuration the check-in delivered is pending, else done.
      timers.push(setTimeout(() => setStage(applyingNow.current ? 'applying' : null), CHECKED_IN_MS));
    } else {
      timers.push(setTimeout(() => setStage(null), SYNC_WAIT_MS));
    }
    return () => timers.forEach(clearTimeout);
    // Only a new stage (or device) restarts a wait: not a new toast or kick function.
  }, [stage, number]);

  return { stage, label: (s) => intl.formatMessage(messages[s ?? 'now']), start };
}
