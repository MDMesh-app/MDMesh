// Sync now: wake a device so it checks in now (forceSync). The server answers whether the wake reaches it and queues
// nothing (AgentAdminResource.forceSync), so all a list can show is the request in flight. A device's page follows
// the device too, through what its own poll already reads: its check-in (DeviceState.updatedAt, written on every
// check-in that reports state) and its configuration status.

import { useEffect, useRef, useState } from 'react';
import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import { forceSync, getDeviceState, type Reach, type SyncMode } from '../api/commands';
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
/** How long the wake waits for the state read at the click. */
export const CLICK_READ_MS = 2_000;
/** One smooth 360° turn of the sync icon (matches --spin-turn in tokens.css). */
export const SPIN_TURN_MS = 850;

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
    defaultMessage: 'No check-in from {number} has shown up after a minute. It syncs when it checks in.',
  },
  sending: { id: 'device.sync.stage.sending', defaultMessage: 'Sending' },
  waiting: { id: 'device.sync.stage.waiting', defaultMessage: 'Waiting' },
  checkedIn: { id: 'device.sync.stage.checkedIn', defaultMessage: 'Checked in' },
  applying: { id: 'device.sync.stage.applying', defaultMessage: 'Applying' },
});

export interface SyncOptions {
  followed?: boolean;
  /** `'interactive'` asks the agent for its 2.5s fast-sync loop while an operator watches the device. */
  mode?: SyncMode;
}

export interface SyncNow {
  /** Whether a sync request for this device is in flight. */
  sending: (number: string) => boolean;
  /**
   * Whether the sync icon for this device is visually spinning (true while the request is in flight and until the
   * current full 360° turn completes, absorbing rapid spam clicks cleanly).
   */
  spinning: (number: string) => boolean;
  /**
   * Wake the device. Toasts the outcome in the same words on every page: not connected, failed, or requested (not
   * when `followed` and the wake reaches the device: the page shows what happens next itself). Resolves to the
   * server's answer, or null when it failed or was coalesced during an active spin/cooldown.
   */
  sync: (number: string, options?: SyncOptions) => Promise<Reach | null>;
}

export function useSyncNow(): SyncNow {
  const intl = useIntl();
  const toast = useToast();
  const [inFlight, setInFlight] = useState<ReadonlySet<string>>(new Set());
  const [spinningSet, setSpinningSet] = useState<ReadonlySet<string>>(new Set());
  // Synchronous locks so rapid spam clicks before React re-renders never fire duplicate network requests or toasts.
  const inFlightRef = useRef(new Set<string>());
  const spinningRef = useRef(new Set<string>());
  const spinTimers = useRef(new Map<string, ReturnType<typeof setTimeout>>());
  const mounted = useRef(true);

  useEffect(() => {
    mounted.current = true;
    const timers = spinTimers.current;
    return () => {
      mounted.current = false;
      for (const t of timers.values()) clearTimeout(t);
      timers.clear();
    };
  }, []);

  const sync = async (number: string, options?: SyncOptions) => {
    if (inFlightRef.current.has(number) || spinningRef.current.has(number)) return null;
    inFlightRef.current.add(number);
    spinningRef.current.add(number);
    const existingTimer = spinTimers.current.get(number);
    if (existingTimer) {
      clearTimeout(existingTimer);
      spinTimers.current.delete(number);
    }
    const startedAt = Date.now();
    setInFlight((s) => new Set(s).add(number));
    setSpinningSet((s) => new Set(s).add(number));
    try {
      const reach = await forceSync(number, options?.mode);
      if (reach.connected === false) toast.push('warn', ...notConnected(intl, number, 'sync', reach.powerMode, reach));
      else if (!(options?.followed && reach.connected))
        toast.push('ok', intl.formatMessage(messages.requested), intl.formatMessage(messages.requestedBody, { number }));
      return reach;
    } catch (e) {
      toast.push('err', intl.formatMessage(messages.failed), apiErrorText(e));
      return null;
    } finally {
      inFlightRef.current.delete(number);
      if (mounted.current) {
        setInFlight((s) => {
          const next = new Set(s);
          next.delete(number);
          return next;
        });
      }
      // Let the icon finish its current full 360° turn cleanly instead of snapping mid-angle on fast responses.
      const elapsed = Math.max(0, Date.now() - startedAt);
      const turns = Math.max(1, Math.ceil(elapsed / SPIN_TURN_MS));
      const remaining = Math.max(0, turns * SPIN_TURN_MS - elapsed);
      const finishSpin = () => {
        spinTimers.current.delete(number);
        spinningRef.current.delete(number);
        if (!mounted.current) return;
        setSpinningSet((s) => {
          if (!s.has(number)) return s;
          const next = new Set(s);
          next.delete(number);
          return next;
        });
      };
      if (remaining === 0) {
        finishSpin();
      } else {
        spinTimers.current.set(number, setTimeout(finishSpin, remaining));
      }
    }
  };

  return {
    sending: (number) => inFlight.has(number),
    spinning: (number) => inFlight.has(number) || spinningSet.has(number),
    sync,
  };
}

/** What a device's page has read about the device (from its own poll). */
export interface SyncSeen {
  /** When the device last checked in with its state (server time): none before its first, or before the poll has answered. */
  updatedAt: number | null | undefined;
  config: ConfigStatus | null;
}

export interface SyncProgress {
  stage: SyncStage | null;
  /** True while the sync icon should smoothly rotate (including completing its full 360° turn after a fast reply). */
  spinning: boolean;
  /** The button's label: the stage in words, or Sync now at rest. */
  label: (stage: SyncStage | null) => string;
  start: () => Promise<void>;
}

/**
 * The device's last check-in as the server has it now, or null before its first. undefined when the read fails or takes
 * longer than [CLICK_READ_MS], so it isn't known.
 */
function lastCheckIn(number: string): Promise<number | null | undefined> {
  return new Promise((resolve) => {
    const late = setTimeout(resolve, CLICK_READ_MS, undefined);
    getDeviceState(number)
      .then((s) => resolve(s?.updatedAt ?? null), () => resolve(undefined))
      .finally(() => clearTimeout(late));
  });
}

/**
 * Sync now on a device's page: sends the wake, then (when the device holds a connection) waits for its check-in,
 * shows "Checked in", and "Applying" while a configuration it was sent is pending. Each wait gives up after
 * [SYNC_WAIT_MS]; the check-in's after one more look, with a toast. `kick` runs the page's poll now.
 */
export function useSyncProgress(number: string | undefined, seen: SyncSeen, kick: () => void): SyncProgress {
  const intl = useIntl();
  const toast = useToast();
  const { spinning: isSpinning, sync } = useSyncNow();
  const [stage, setStage] = useState<SyncStage | null>(null);
  // The device's last check-in as read at the click: a later one came after the click. What the page's poll had read
  // won't do, since a check-in from just before the click may not be in it yet. Server times compared with each other,
  // so the browser's clock doesn't matter.
  const before = useRef<number | null>(null);
  const seq = useRef(0);

  useEffect(() => {
    seq.current++;
    setStage(null);
  }, [number]);

  async function start() {
    if (!number) return;
    const mine = ++seq.current;
    setStage('sending');
    // Read before the wake goes out: a read after it could already hold the device's answer. Without one, no later
    // check-in can be told from an earlier one, so there is nothing to follow: the "Sync requested" toast says it all.
    const last = await lastCheckIn(number);
    if (mine !== seq.current) return;
    const followed = last !== undefined;
    const reach = await sync(number, { followed, mode: 'interactive' });
    if (mine !== seq.current) return;
    if (followed) before.current = last;
    kick();
    // Only a wake that reaches the device has a check-in to wait for. Not connected: the toast says it syncs at its
    // next check-in. A server too old to say: the "Sync requested" toast, as before.
    setStage(followed && reach?.connected ? 'waiting' : null);
  }

  const { updatedAt, config } = seen;
  useEffect(() => {
    if (stage !== 'waiting' || updatedAt == null) return;
    if (before.current == null || updatedAt > before.current) setStage('checkedIn');
  }, [stage, updatedAt]);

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
      // Then "Applying" while the configuration the check-in delivered is pending, else done. A fresh look first: the
      // round that found the check-in may have read the configuration before it.
      kick();
      timers.push(setTimeout(() => setStage(applyingNow.current ? 'applying' : null), CHECKED_IN_MS));
    } else {
      timers.push(setTimeout(() => setStage(null), SYNC_WAIT_MS));
    }
    return () => timers.forEach(clearTimeout);
    // Only a new stage (or device) restarts a wait: not a new toast or kick function.
  }, [stage, number]);

  const spinning = stage !== 'checkedIn' && (stage !== null || (number != null && isSpinning(number)));
  return { stage, spinning, label: (s) => intl.formatMessage(messages[s ?? 'now']), start };
}
