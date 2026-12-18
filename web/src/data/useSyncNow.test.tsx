// Sync now on a device's page walks only what really happens (useSyncProgress): the request, the wait for the woken
// device's check-in, "Checked in", and "Applying" while a configuration it was sent is pending.
import { act, renderHook } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { forceSync } from '../api/commands';
import type { ConfigStatus } from '../api/configSync';
import { IntlRoot } from '../i18n/IntlRoot';
import { ToastProvider } from '../ui/toast';
import { CHECKED_IN_MS, SYNC_WAIT_MS, useSyncNow, useSyncProgress, type SyncSeen } from './useSyncNow';

vi.mock('../api/commands', async (original) => ({ ...(await original<typeof import('../api/commands')>()), forceSync: vi.fn() }));
const sync = vi.mocked(forceSync);

const wrapper = ({ children }: { children: ReactNode }) => (
  <IntlRoot>
    <ToastProvider>{children}</ToastProvider>
  </IntlRoot>
);
const inSync: ConfigStatus = { configurationId: 3, supported: true, inSync: true };
const applying: ConfigStatus = { ...inSync, inSync: false, lastCommand: { id: 9, status: 'delivered' } };
const toasts = () => [...document.querySelectorAll('.toast')].map((t) => t.textContent);

function setup(seen: SyncSeen) {
  const kick = vi.fn();
  const view = renderHook((s: SyncSeen) => useSyncProgress('WH-1', s, kick), { wrapper, initialProps: seen });
  const start = async () => {
    await act(async () => {
      await view.result.current.start();
    });
  };
  return { ...view, kick, start, stage: () => view.result.current.stage };
}

beforeEach(() => vi.useFakeTimers());
afterEach(() => {
  vi.useRealTimers();
  sync.mockReset();
});

describe('useSyncProgress', () => {
  it('walks Sending, Waiting, Checked in, Applying, then rests', async () => {
    let answer: (v: { connected: boolean }) => void = () => {};
    sync.mockReturnValue(new Promise((r) => (answer = r)));
    const seen: SyncSeen = { loaded: true, updatedAt: 1_000, config: inSync };
    const { stage, rerender, kick, result } = setup(seen);

    let started!: Promise<void>;
    act(() => {
      started = result.current.start();
    });
    expect(stage()).toBe('sending');
    await act(async () => {
      answer({ connected: true });
      await started;
    });
    expect(stage()).toBe('waiting');
    expect(kick).toHaveBeenCalledTimes(1);
    // A poll that brings no newer check-in keeps it waiting.
    rerender({ ...seen });
    expect(stage()).toBe('waiting');

    // The device checked in: a later updatedAt than the one seen at the click, with a configuration on its way.
    rerender({ loaded: true, updatedAt: 2_000, config: applying });
    expect(stage()).toBe('checkedIn');
    expect(result.current.label('checkedIn')).toBe('Checked in');
    act(() => vi.advanceTimersByTime(CHECKED_IN_MS));
    expect(stage()).toBe('applying');
    rerender({ loaded: true, updatedAt: 2_000, config: inSync });
    expect(stage()).toBeNull();
    // The page's own button showed each stage: no toast.
    expect(toasts()).toEqual([]);
  });

  it('compares check-ins with each other, not with the browser’s clock', async () => {
    sync.mockResolvedValue({ connected: true });
    // Server times far behind this browser's Date.now(): a clock-based check would never see the check-in.
    const { start, stage, rerender } = setup({ loaded: true, updatedAt: 5, config: inSync });
    await start();
    rerender({ loaded: true, updatedAt: 6, config: inSync });
    expect(stage()).toBe('checkedIn');
    act(() => vi.advanceTimersByTime(CHECKED_IN_MS));
    // Nothing to apply: done after the tick.
    expect(stage()).toBeNull();
  });

  it('takes the first state read as the one before, when it hadn’t loaded at the click', async () => {
    sync.mockResolvedValue({ connected: true });
    const { start, stage, rerender } = setup({ loaded: false, updatedAt: undefined, config: null });
    await start();
    // The state's first answer is an old check-in, not the device's reply.
    rerender({ loaded: true, updatedAt: 1_000, config: null });
    expect(stage()).toBe('waiting');
    rerender({ loaded: true, updatedAt: 1_500, config: null });
    expect(stage()).toBe('checkedIn');
  });

  it('after a minute with no check-in, says so and stops', async () => {
    sync.mockResolvedValue({ connected: true });
    const { start, stage, kick } = setup({ loaded: true, updatedAt: 1_000, config: inSync });
    await start();
    act(() => vi.advanceTimersByTime(2_000));
    // One early look: the poll runs again soon after the wake.
    expect(kick).toHaveBeenCalledTimes(2);
    act(() => vi.advanceTimersByTime(SYNC_WAIT_MS - 2_000));
    // At the minute, one last look, and the answer is awaited before giving up.
    expect(kick).toHaveBeenCalledTimes(3);
    expect(stage()).toBe('waiting');
    expect(toasts()).toEqual([]);
    act(() => vi.advanceTimersByTime(2_000));
    expect(stage()).toBeNull();
    expect(toasts()).toEqual(['No check-in yetWH-1 didn’t check in within a minute. It syncs at its next check-in.']);
  });

  it('in a tab that stopped polling, finds the check-in with its last look instead of saying there was none', async () => {
    sync.mockResolvedValue({ connected: true });
    const { start, stage, kick, rerender } = setup({ loaded: true, updatedAt: 1_000, config: inSync });
    await start();
    // Hidden: the page reads nothing more, though the device checked in seconds after the click.
    act(() => vi.advanceTimersByTime(SYNC_WAIT_MS));
    expect(kick).toHaveBeenCalledTimes(3);
    // The last look's answer: the check-in.
    rerender({ loaded: true, updatedAt: 2_000, config: inSync });
    expect(stage()).toBe('checkedIn');
    act(() => vi.advanceTimersByTime(SYNC_WAIT_MS));
    expect(stage()).toBeNull();
    expect(toasts()).toEqual([]);
  });

  it('a check-in ends the wait: no "No check-in yet" a minute after the click', async () => {
    sync.mockResolvedValue({ connected: true });
    const { start, stage, rerender } = setup({ loaded: true, updatedAt: 1_000, config: inSync });
    await start();
    rerender({ loaded: true, updatedAt: 2_000, config: inSync });
    act(() => vi.advanceTimersByTime(2 * SYNC_WAIT_MS));
    expect(stage()).toBeNull();
    expect(toasts()).toEqual([]);
  });

  it('forgets a request still out when the page moves to another device', async () => {
    let answer!: (r: { connected: boolean }) => void;
    sync.mockReturnValue(new Promise((r) => (answer = r)));
    const seen: SyncSeen = { loaded: true, updatedAt: 1_000, config: inSync };
    const { result, rerender } = renderHook(({ number }: { number: string }) => useSyncProgress(number, seen, vi.fn()), {
      wrapper,
      initialProps: { number: 'WH-1' },
    });
    let started!: Promise<void>;
    act(() => {
      started = result.current.start();
    });
    expect(result.current.stage).toBe('sending');
    rerender({ number: 'WH-2' });
    expect(result.current.stage).toBeNull();
    // WH-1's answer arrives on WH-2's page: WH-2 isn't waiting for anything.
    await act(async () => {
      answer({ connected: true });
      await started;
    });
    expect(result.current.stage).toBeNull();
  });

  it('does not wait for a device the wake can’t reach', async () => {
    sync.mockResolvedValue({ connected: false });
    const { start, stage } = setup({ loaded: true, updatedAt: 1_000, config: inSync });
    await start();
    expect(stage()).toBeNull();
    expect(toasts()).toEqual(['WH-1 isn’t connected right nowIt syncs at its next check-in.']);
  });

  it('stops showing Applying after a minute, when the device never finishes', async () => {
    sync.mockResolvedValue({ connected: true });
    const { start, stage, rerender } = setup({ loaded: true, updatedAt: 1_000, config: applying });
    await start();
    rerender({ loaded: true, updatedAt: 2_000, config: applying });
    act(() => vi.advanceTimersByTime(CHECKED_IN_MS));
    expect(stage()).toBe('applying');
    act(() => vi.advanceTimersByTime(SYNC_WAIT_MS));
    expect(stage()).toBeNull();
  });
});

describe('useSyncNow', () => {
  it('marks only the device whose request is out, until the server answers, and says it was asked', async () => {
    let answer!: (r: { connected: boolean }) => void;
    sync.mockReturnValue(new Promise((r) => (answer = r)));
    const { result } = renderHook(() => useSyncNow(), { wrapper });
    let done!: Promise<unknown>;
    act(() => {
      done = result.current.sync('WH-1');
    });
    expect([result.current.sending('WH-1'), result.current.sending('WH-2')]).toEqual([true, false]);
    await act(async () => {
      answer({ connected: true });
      await done;
    });
    expect(result.current.sending('WH-1')).toBe(false);
    expect(toasts()).toEqual(['Sync requestedWH-1 checks in now.']);
  });
});
