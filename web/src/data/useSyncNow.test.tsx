// Sync now on a device's page walks only what really happens (useSyncProgress): the request, the wait for the woken
// device's check-in, "Checked in", and "Applying" while a configuration it was sent is pending.
import { act, renderHook } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { forceSync, getDeviceState, type DeviceState } from '../api/commands';
import type { ConfigStatus } from '../api/configSync';
import { IntlRoot } from '../i18n/IntlRoot';
import { ToastProvider } from '../ui/toast';
import { CHECKED_IN_MS, CLICK_READ_MS, SPIN_TURN_MS, SYNC_WAIT_MS, useSyncNow, useSyncProgress, type SyncSeen } from './useSyncNow';

vi.mock('../api/commands', async (original) => ({
  ...(await original<typeof import('../api/commands')>()),
  forceSync: vi.fn(),
  getDeviceState: vi.fn(),
}));
const sync = vi.mocked(forceSync);
/** The state as the server has it, read at the click. */
const read = vi.mocked(getDeviceState);
const state = (updatedAt: number) => ({ updatedAt }) as DeviceState;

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

beforeEach(() => {
  vi.useFakeTimers();
  read.mockResolvedValue(state(1_000));
});
afterEach(() => {
  vi.useRealTimers();
  sync.mockReset();
  read.mockReset();
});

describe('useSyncProgress', () => {
  it('walks Sending, Waiting, Checked in, Applying, then rests', async () => {
    let answer: (v: { connected: boolean }) => void = () => {};
    sync.mockReturnValue(new Promise((r) => (answer = r)));
    const seen: SyncSeen = { updatedAt: 1_000, config: inSync };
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
    expect(sync).toHaveBeenCalledWith('WH-1', 'interactive');
    expect(stage()).toBe('waiting');
    expect(kick).toHaveBeenCalledTimes(1);
    // A poll that brings no newer check-in keeps it waiting.
    rerender({ ...seen });
    expect(stage()).toBe('waiting');

    // The device checked in: a later updatedAt than the one read at the click, with a configuration on its way.
    rerender({ updatedAt: 2_000, config: applying });
    expect(stage()).toBe('checkedIn');
    expect(result.current.label('checkedIn')).toBe('Checked in');
    // Another look: the round that found the check-in may have read the configuration before it.
    expect(kick).toHaveBeenCalledTimes(2);
    act(() => vi.advanceTimersByTime(CHECKED_IN_MS));
    expect(stage()).toBe('applying');
    rerender({ updatedAt: 2_000, config: inSync });
    expect(stage()).toBeNull();
    // The page's own button showed each stage: no toast.
    expect(toasts()).toEqual([]);
  });

  it('compares check-ins with each other, not with the browser’s clock', async () => {
    sync.mockResolvedValue({ connected: true });
    read.mockResolvedValue(state(5));
    // Server times far behind this browser's Date.now(): a clock-based check would never see the check-in.
    const { start, stage, rerender } = setup({ updatedAt: 5, config: inSync });
    await start();
    rerender({ updatedAt: 6, config: inSync });
    expect(stage()).toBe('checkedIn');
    act(() => vi.advanceTimersByTime(CHECKED_IN_MS));
    // Nothing to apply: done after the tick.
    expect(stage()).toBeNull();
  });

  it('doesn’t take the page’s first state read for the answer, when it hadn’t loaded at the click', async () => {
    sync.mockResolvedValue({ connected: true });
    const { start, stage, rerender } = setup({ updatedAt: undefined, config: null });
    await start();
    // The state's first answer is an old check-in, not the device's reply.
    rerender({ updatedAt: 1_000, config: null });
    expect(stage()).toBe('waiting');
    rerender({ updatedAt: 1_500, config: null });
    expect(stage()).toBe('checkedIn');
  });

  it('doesn’t count a check-in from before the click that the page hadn’t read yet', async () => {
    sync.mockResolvedValue({ connected: true });
    // The page's last poll saw 1 000; the device has checked in since, before the click.
    read.mockResolvedValue(state(1_800));
    const { start, stage, rerender } = setup({ updatedAt: 1_000, config: inSync });
    await start();
    rerender({ updatedAt: 1_800, config: inSync });
    expect(stage()).toBe('waiting');
    act(() => vi.advanceTimersByTime(SYNC_WAIT_MS + 2_000));
    expect(stage()).toBeNull();
    expect(toasts()).toEqual(['No check-in yetNo check-in from WH-1 has shown up after a minute. It syncs when it checks in.']);
  });

  it('counts the first check-in of a device that has never checked in', async () => {
    sync.mockResolvedValue({ connected: true });
    read.mockResolvedValue(null);
    const { start, stage, rerender } = setup({ updatedAt: null, config: null });
    await start();
    expect(stage()).toBe('waiting');
    rerender({ updatedAt: 1_000, config: null });
    expect(stage()).toBe('checkedIn');
    expect(toasts()).toEqual([]);
  });

  it('reads the state before it wakes the device, so the answer is never taken for the one before', async () => {
    let answer!: (s: DeviceState) => void;
    read.mockReturnValue(new Promise((r) => (answer = r)));
    sync.mockResolvedValue({ connected: true });
    const { result, stage } = setup({ updatedAt: 1_000, config: inSync });
    let started!: Promise<void>;
    act(() => {
      started = result.current.start();
    });
    expect(stage()).toBe('sending');
    expect(sync).not.toHaveBeenCalled();
    await act(async () => {
      answer(state(1_000));
      await started;
    });
    expect(sync).toHaveBeenCalledTimes(1);
    expect(stage()).toBe('waiting');
  });

  it.each([
    ['fails', () => read.mockRejectedValue(new Error('no answer'))],
    ['is slow', () => read.mockReturnValue(new Promise((r) => setTimeout(r, 2 * CLICK_READ_MS, state(1_000))))],
  ])('when the read at the click %s, wakes the device and says only that', async (_what, reads) => {
    sync.mockResolvedValue({ connected: true });
    reads();
    const { result, stage, rerender } = setup({ updatedAt: 1_000, config: inSync });
    let started!: Promise<void>;
    act(() => {
      started = result.current.start();
    });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(CLICK_READ_MS);
      await started;
    });
    expect(sync).toHaveBeenCalledTimes(1);
    expect(stage()).toBeNull();
    expect(toasts()).toEqual(['Sync requestedWH-1 checks in now.']);
    // A newer check-in may be from before the click: nothing is claimed, now, once the slow read is in, or at the minute.
    rerender({ updatedAt: 1_800, config: inSync });
    expect(stage()).toBeNull();
    await act(async () => void (await vi.advanceTimersByTimeAsync(SYNC_WAIT_MS + 2_000 - CLICK_READ_MS)));
    expect(stage()).toBeNull();
    expect(toasts().join()).not.toMatch(/No check-in yet/);
  });

  it('a second click waits for a check-in of its own, whatever the first one’s read then says', async () => {
    sync.mockResolvedValue({ connected: true });
    let first!: (s: DeviceState) => void;
    read.mockReturnValueOnce(new Promise((r) => (first = r))).mockResolvedValueOnce(state(1_800));
    const { result, start, stage, rerender } = setup({ updatedAt: 1_000, config: inSync });
    let started!: Promise<void>;
    act(() => {
      started = result.current.start();
    });
    await start();
    await act(async () => {
      first(state(1_000));
      await started;
    });
    rerender({ updatedAt: 1_800, config: inSync });
    expect(stage()).toBe('waiting');
    rerender({ updatedAt: 2_500, config: inSync });
    expect(stage()).toBe('checkedIn');
    act(() => vi.advanceTimersByTime(CHECKED_IN_MS));

    // Clicked again after an answer: that answer is now the one before.
    read.mockResolvedValue(state(2_500));
    await start();
    expect(stage()).toBe('waiting');
    rerender({ updatedAt: 3_000, config: inSync });
    expect(stage()).toBe('checkedIn');
  });

  it('after a minute with no check-in, says so and stops', async () => {
    sync.mockResolvedValue({ connected: true });
    const { start, stage, kick } = setup({ updatedAt: 1_000, config: inSync });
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
    expect(toasts()).toEqual(['No check-in yetNo check-in from WH-1 has shown up after a minute. It syncs when it checks in.']);
  });

  it('in a tab that stopped polling, finds the check-in with its last look instead of saying there was none', async () => {
    sync.mockResolvedValue({ connected: true });
    const { start, stage, kick, rerender } = setup({ updatedAt: 1_000, config: inSync });
    await start();
    // Hidden: the page reads nothing more, though the device checked in seconds after the click.
    act(() => vi.advanceTimersByTime(SYNC_WAIT_MS));
    expect(kick).toHaveBeenCalledTimes(3);
    // The last look's answer: the check-in.
    rerender({ updatedAt: 2_000, config: inSync });
    expect(stage()).toBe('checkedIn');
    act(() => vi.advanceTimersByTime(SYNC_WAIT_MS));
    expect(stage()).toBeNull();
    expect(toasts()).toEqual([]);
  });

  it('a check-in ends the wait: no "No check-in yet" a minute after the click', async () => {
    sync.mockResolvedValue({ connected: true });
    const { start, stage, rerender } = setup({ updatedAt: 1_000, config: inSync });
    await start();
    rerender({ updatedAt: 2_000, config: inSync });
    act(() => vi.advanceTimersByTime(2 * SYNC_WAIT_MS));
    expect(stage()).toBeNull();
    expect(toasts()).toEqual([]);
  });

  it('forgets a request still out when the page moves to another device', async () => {
    let answer!: (r: { connected: boolean }) => void;
    sync.mockReturnValue(new Promise((r) => (answer = r)));
    const seen: SyncSeen = { updatedAt: 1_000, config: inSync };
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
    const { start, stage } = setup({ updatedAt: 1_000, config: inSync });
    await start();
    expect(stage()).toBeNull();
    expect(toasts()).toEqual(['WH-1 isn’t connected right nowIt syncs at its next check-in.']);
  });

  it('stops showing Applying after a minute, when the device never finishes', async () => {
    sync.mockResolvedValue({ connected: true });
    const { start, stage, rerender } = setup({ updatedAt: 1_000, config: applying });
    await start();
    rerender({ updatedAt: 2_000, config: applying });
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
    expect(sync).toHaveBeenCalledWith('WH-1', undefined);
    expect(toasts()).toEqual(['Sync requestedWH-1 checks in now.']);
  });

  it('forwards mode: interactive when passed in sync options', async () => {
    sync.mockResolvedValue({ connected: true });
    const { result } = renderHook(() => useSyncNow(), { wrapper });
    await act(async () => {
      await result.current.sync('WH-1', { mode: 'interactive' });
    });
    expect(sync).toHaveBeenCalledWith('WH-1', 'interactive');
  });

  it('absorbs spam clicks while spinning and completes a full turn before allowing another sync', async () => {
    sync.mockResolvedValue({ connected: true });
    const { result } = renderHook(() => useSyncNow(), { wrapper });

    await act(async () => {
      await Promise.all([
        result.current.sync('WH-1'),
        result.current.sync('WH-1'),
        result.current.sync('WH-1'),
      ]);
    });
    expect(sync).toHaveBeenCalledTimes(1);
    expect(result.current.sending('WH-1')).toBe(false);
    expect(result.current.spinning('WH-1')).toBe(true);

    // Spam click mid-turn: still absorbed cleanly.
    await act(async () => {
      await result.current.sync('WH-1');
    });
    expect(sync).toHaveBeenCalledTimes(1);

    // After the full 360° turn finishes, spinning clears and a new click fires normally.
    act(() => vi.advanceTimersByTime(SPIN_TURN_MS));
    expect(result.current.spinning('WH-1')).toBe(false);
    await act(async () => {
      await result.current.sync('WH-1');
    });
    expect(sync).toHaveBeenCalledTimes(2);
  });
});
