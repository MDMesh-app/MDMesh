// Bulk force-sync runner and toast formatter shared by DevicesPage (selected devices) and ConfigurationsPage
// (configuration card menu). Guards against concurrent / double-click submissions per key.
import { useCallback, useEffect, useRef, useState } from 'react';
import { defineMessages, useIntl, type IntlShape, type NoMessageValues } from 'react-intl';
import { bulkForceSync, type BulkSyncRequest, type BulkSyncResult } from '../api/commands';
import { apiErrorText } from '../api/errorText';
import { useToast } from '../ui/toast';

const messages = defineMessages<
  Record<'requested' | 'noneConnected' | 'noneSynced' | 'failed' | 'emptyBody', NoMessageValues> &
    Record<'wokenSegment' | 'notConnectedSegment' | 'skippedSegment' | 'allNotConnectedBody' | 'allSkippedBody', { count: number }> &
    Record<'singleSentence', { segment: string }> &
    Record<'joinTwo', { a: string; b: string }> &
    Record<'joinThree', { a: string; b: string; c: string }>
>({
  requested: { id: 'sync.bulk.requested', defaultMessage: 'Sync requested' },
  noneConnected: { id: 'sync.bulk.noneConnected', defaultMessage: 'No devices connected' },
  noneSynced: { id: 'sync.bulk.noneSynced', defaultMessage: 'No devices synced' },
  failed: { id: 'sync.bulk.failed', defaultMessage: 'Sync failed' },
  wokenSegment: {
    id: 'sync.bulk.wokenSegment',
    defaultMessage: 'Woke {count, plural, one {# device} other {# devices}}',
  },
  notConnectedSegment: {
    id: 'sync.bulk.notConnectedSegment',
    defaultMessage:
      '{count, plural, one {# not connected (syncs at next check-in)} other {# not connected (sync at next check-in)}}',
  },
  skippedSegment: { id: 'sync.bulk.skippedSegment', defaultMessage: '{count} skipped' },
  allNotConnectedBody: {
    id: 'sync.bulk.allNotConnectedBody',
    defaultMessage:
      '{count, plural, one {# device is not connected and will sync at its next check-in.} other {# devices are not connected and will sync at their next check-in.}}',
  },
  allSkippedBody: {
    id: 'sync.bulk.allSkippedBody',
    defaultMessage: '{count, plural, one {# device was skipped.} other {# devices were skipped.}}',
  },
  emptyBody: { id: 'sync.bulk.emptyBody', defaultMessage: 'No active devices to sync.' },
  singleSentence: { id: 'sync.bulk.singleSentence', defaultMessage: '{segment}.' },
  joinTwo: { id: 'sync.bulk.joinTwo', defaultMessage: '{a}; {b}.' },
  joinThree: { id: 'sync.bulk.joinThree', defaultMessage: '{a}; {b}; {c}.' },
});

/**
 * Formats an honest toast `[tone, title, body]` for a bulk force-sync answer:
 * omits zero segments, uses `ok` only when every target woke, and explains clearly when `woken === 0`.
 */
export function bulkSyncToast(intl: IntlShape, result: BulkSyncResult): ['ok' | 'warn', string, string] {
  const { woken, notConnected, skipped } = result;
  if (woken === 0) {
    if (notConnected > 0 && skipped === 0) {
      return [
        'warn',
        intl.formatMessage(messages.noneConnected),
        intl.formatMessage(messages.allNotConnectedBody, { count: notConnected }),
      ];
    }
    if (notConnected === 0 && skipped > 0) {
      return [
        'warn',
        intl.formatMessage(messages.noneSynced),
        intl.formatMessage(messages.allSkippedBody, { count: skipped }),
      ];
    }
    if (notConnected > 0 && skipped > 0) {
      return [
        'warn',
        intl.formatMessage(messages.noneConnected),
        intl.formatMessage(messages.joinTwo, {
          a: intl.formatMessage(messages.notConnectedSegment, { count: notConnected }),
          b: intl.formatMessage(messages.skippedSegment, { count: skipped }),
        }),
      ];
    }
    return ['warn', intl.formatMessage(messages.noneSynced), intl.formatMessage(messages.emptyBody)];
  }

  const segments: string[] = [intl.formatMessage(messages.wokenSegment, { count: woken })];
  if (notConnected > 0) segments.push(intl.formatMessage(messages.notConnectedSegment, { count: notConnected }));
  if (skipped > 0) segments.push(intl.formatMessage(messages.skippedSegment, { count: skipped }));

  const body =
    segments.length === 1
      ? intl.formatMessage(messages.singleSentence, { segment: segments[0] })
      : segments.length === 2
        ? intl.formatMessage(messages.joinTwo, { a: segments[0], b: segments[1] })
        : intl.formatMessage(messages.joinThree, { a: segments[0], b: segments[1], c: segments[2] });
  const tone = notConnected > 0 || skipped > 0 ? 'warn' : 'ok';
  return [tone, intl.formatMessage(messages.requested), body];
}

export interface BulkSyncRunner {
  /** Whether a bulk sync request for `key` is currently in flight. */
  syncing: (key: string) => boolean;
  /** Sends a bulk force-sync request guarded by `key`, toasts the outcome, and returns the result (or null). */
  run: (key: string, req: BulkSyncRequest) => Promise<BulkSyncResult | null>;
}

/** Minimum spin floor (matches useSyncNow SPIN_TURN_MS) so fast answers complete one visible turn. */
export const BULK_SYNC_SPIN_MS = 850;

export function useBulkSync(): BulkSyncRunner {
  const intl = useIntl();
  const toast = useToast();
  const [inFlight, setInFlight] = useState<ReadonlySet<string>>(new Set());
  // Synchronous lock so double-clicks before React re-renders never fire duplicate requests or toasts.
  const inFlightRef = useRef(new Set<string>());
  const timers = useRef(new Set<{ id: ReturnType<typeof setTimeout>; resolve: () => void }>());
  const mounted = useRef(true);

  useEffect(() => {
    mounted.current = true;
    const activeTimers = timers.current;
    return () => {
      mounted.current = false;
      for (const entry of activeTimers) {
        clearTimeout(entry.id);
        entry.resolve();
      }
      activeTimers.clear();
    };
  }, []);

  const run = useCallback(
    async (key: string, req: BulkSyncRequest): Promise<BulkSyncResult | null> => {
      if (inFlightRef.current.has(key)) return null;
      inFlightRef.current.add(key);
      setInFlight((s) => new Set(s).add(key));
      const startedAt = Date.now();
      let res: BulkSyncResult | null = null;
      try {
        res = await bulkForceSync(req);
        toast.push(...bulkSyncToast(intl, res));
      } catch (e) {
        toast.push('err', intl.formatMessage(messages.failed), apiErrorText(e));
      }
      const remaining = BULK_SYNC_SPIN_MS - (Date.now() - startedAt);
      if (remaining > 0 && mounted.current) {
        await new Promise<void>((resolve) => {
          const entry = {
            id: setTimeout(() => {
              timers.current.delete(entry);
              resolve();
            }, remaining),
            resolve,
          };
          timers.current.add(entry);
        });
      }
      inFlightRef.current.delete(key);
      if (mounted.current) {
        setInFlight((s) => {
          if (!s.has(key)) return s;
          const next = new Set(s);
          next.delete(key);
          return next;
        });
      }
      return res;
    },
    [intl, toast],
  );

  const syncing = useCallback((key: string) => inFlight.has(key), [inFlight]);
  return { syncing, run };
}
