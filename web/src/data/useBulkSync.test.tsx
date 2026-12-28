import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { createIntl, createIntlCache, IntlProvider } from 'react-intl';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { bulkForceSync, type BulkSyncRequest, type BulkSyncResult } from '../api/commands';
import { ToastProvider } from '../ui/toast';
import { BULK_SYNC_SPIN_MS, bulkSyncToast, useBulkSync } from './useBulkSync';

vi.mock('../api/commands', async (actual) => ({
  ...(await actual<typeof import('../api/commands')>()),
  bulkForceSync: vi.fn(),
}));

const bulkSync = vi.mocked(bulkForceSync);
const intl = createIntl({ locale: 'en', defaultLocale: 'en' }, createIntlCache());

afterEach(() => {
  vi.useRealTimers();
  bulkSync.mockReset();
});

describe('bulkSyncToast', () => {
  it('returns ok when every targeted device woke, omitting zero segments', () => {
    expect(bulkSyncToast(intl, { woken: 1, notConnected: 0, skipped: 0 })).toEqual([
      'ok',
      'Sync requested',
      'Woke 1 device.',
    ]);
    expect(bulkSyncToast(intl, { woken: 5, notConnected: 0, skipped: 0 })).toEqual([
      'ok',
      'Sync requested',
      'Woke 5 devices.',
    ]);
  });

  it('returns warn and includes only non-zero segments when some devices did not wake', () => {
    expect(bulkSyncToast(intl, { woken: 2, notConnected: 1, skipped: 0 })).toEqual([
      'warn',
      'Sync requested',
      'Woke 2 devices; 1 not connected (syncs at next check-in).',
    ]);
    expect(bulkSyncToast(intl, { woken: 2, notConnected: 3, skipped: 0 })).toEqual([
      'warn',
      'Sync requested',
      'Woke 2 devices; 3 not connected (sync at next check-in).',
    ]);
    expect(bulkSyncToast(intl, { woken: 2, notConnected: 0, skipped: 1 })).toEqual([
      'warn',
      'Sync requested',
      'Woke 2 devices; 1 skipped.',
    ]);
    expect(bulkSyncToast(intl, { woken: 3, notConnected: 2, skipped: 1 })).toEqual([
      'warn',
      'Sync requested',
      'Woke 3 devices; 2 not connected (sync at next check-in); 1 skipped.',
    ]);
  });

  it('explains clearly when woken is zero', () => {
    expect(bulkSyncToast(intl, { woken: 0, notConnected: 1, skipped: 0 })).toEqual([
      'warn',
      'No devices connected',
      '1 device is not connected and will sync at its next check-in.',
    ]);
    expect(bulkSyncToast(intl, { woken: 0, notConnected: 4, skipped: 0 })).toEqual([
      'warn',
      'No devices connected',
      '4 devices are not connected and will sync at their next check-in.',
    ]);
    expect(bulkSyncToast(intl, { woken: 0, notConnected: 0, skipped: 1 })).toEqual([
      'warn',
      'No devices synced',
      '1 device was skipped.',
    ]);
    expect(bulkSyncToast(intl, { woken: 0, notConnected: 0, skipped: 3 })).toEqual([
      'warn',
      'No devices synced',
      '3 devices were skipped.',
    ]);
    expect(bulkSyncToast(intl, { woken: 0, notConnected: 2, skipped: 1 })).toEqual([
      'warn',
      'No devices connected',
      '2 not connected (sync at next check-in); 1 skipped.',
    ]);
    expect(bulkSyncToast(intl, { woken: 0, notConnected: 0, skipped: 0 })).toEqual([
      'warn',
      'No devices synced',
      'No active devices to sync.',
    ]);
  });
});

function Harness({ syncKey, req }: { syncKey: string; req: BulkSyncRequest }) {
  const { syncing, run } = useBulkSync();
  return (
    <button type="button" data-syncing={String(syncing(syncKey))} onClick={() => void run(syncKey, req)}>
      Trigger sync
    </button>
  );
}

function renderHarness(syncKey = 'devices', req: BulkSyncRequest = { deviceIds: [1, 2] }) {
  return render(
    <IntlProvider locale="en" defaultLocale="en">
      <ToastProvider>
        <Harness syncKey={syncKey} req={req} />
      </ToastProvider>
    </IntlProvider>,
  );
}

describe('useBulkSync', () => {
  it('coalesces synchronous double-clicks while in flight and allows a new sync once finished', async () => {
    let resolveFirst!: (v: BulkSyncResult) => void;
    bulkSync.mockImplementationOnce(() => new Promise<BulkSyncResult>((r) => (resolveFirst = r)));
    bulkSync.mockResolvedValueOnce({ woken: 2, notConnected: 0, skipped: 0 });

    renderHarness();
    const btn = screen.getByRole('button', { name: 'Trigger sync' });

    fireEvent.click(btn);
    fireEvent.click(btn);
    expect(bulkSync).toHaveBeenCalledTimes(1);
    expect(btn.getAttribute('data-syncing')).toBe('true');

    await act(async () => {
      resolveFirst({ woken: 1, notConnected: 1, skipped: 0 });
    });
    expect(await screen.findByText('Woke 1 device; 1 not connected (syncs at next check-in).')).toBeTruthy();
    await waitFor(() => expect(btn.getAttribute('data-syncing')).toBe('false'), { timeout: 2500 });

    fireEvent.click(btn);
    await waitFor(() => expect(bulkSync).toHaveBeenCalledTimes(2));
    expect(await screen.findByText('Woke 2 devices.')).toBeTruthy();
  });

  it('keeps syncing true for at least BULK_SYNC_SPIN_MS (850 ms) even when the server responds instantly', async () => {
    vi.useFakeTimers();
    bulkSync.mockResolvedValueOnce({ woken: 3, notConnected: 0, skipped: 0 });

    renderHarness();
    const btn = screen.getByRole('button', { name: 'Trigger sync' });

    fireEvent.click(btn);
    expect(btn.getAttribute('data-syncing')).toBe('true');

    // Resolve microtasks + advance just short of the spin floor: still spinning.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(BULK_SYNC_SPIN_MS - 100);
    });
    expect(btn.getAttribute('data-syncing')).toBe('true');

    // Passing the spin floor finishes the spin cleanly.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(150);
    });
    expect(btn.getAttribute('data-syncing')).toBe('false');
  });

  it('resolves run() cleanly if unmounted during the minimum spin delay', async () => {
    vi.useFakeTimers();
    bulkSync.mockResolvedValueOnce({ woken: 1, notConnected: 0, skipped: 0 });
    let runner!: ReturnType<typeof useBulkSync>;
    function Capture() {
      runner = useBulkSync();
      return null;
    }
    const { unmount } = render(
      <IntlProvider locale="en" defaultLocale="en">
        <ToastProvider>
          <Capture />
        </ToastProvider>
      </IntlProvider>,
    );

    const pending = runner.run('devices', { deviceIds: [1] });
    // Let bulkForceSync resolve so run() is now awaiting the 850ms spin floor timer.
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    unmount();
    const res = await pending;
    expect(res).toEqual({ woken: 1, notConnected: 0, skipped: 0 });
  });

  it('toasts translated server errors on failure', async () => {
    bulkSync.mockRejectedValueOnce(new ApiError('error.agent.sync.tooMany', 'ERROR', 200));

    renderHarness();
    fireEvent.click(screen.getByRole('button', { name: 'Trigger sync' }));

    expect(await screen.findByText('Sync failed')).toBeTruthy();
    expect(
      screen.getByText('You can sync at most 1,000 devices at once. Narrow the selection and try again.'),
    ).toBeTruthy();
  });
});
