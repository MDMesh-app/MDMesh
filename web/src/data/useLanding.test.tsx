import { act, renderHook } from '@testing-library/react';
import { useLayoutEffect } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { SyncCheck } from './fleetHealth';
import { LANDING_WAIT_MS, useLanding } from './useLanding';

beforeEach(() => void vi.useFakeTimers());
afterEach(() => void vi.useRealTimers());

const shape = ({ landed, late }: { landed: boolean; late: boolean }) => ({ landed, late });

describe('useLanding', () => {
  it('stays landed in full when the wait runs out just as the answers are drawn', () => {
    // A layout effect runs with the page drawn and the wait's own clean-up still to come: a busy browser runs a due
    // timer there.
    const { result, rerender } = renderHook(
      ({ check }: { check: SyncCheck }) => {
        const landing = useLanding(true, check);
        useLayoutEffect(() => {
          if (landing.landed) vi.advanceTimersByTime(LANDING_WAIT_MS);
        }, [landing.landed]);
        return landing;
      },
      { initialProps: { check: 'pending' as SyncCheck } },
    );
    expect(shape(result.current)).toEqual({ landed: false, late: false });
    rerender({ check: 'complete' });
    expect(shape(result.current)).toEqual({ landed: true, late: false });
  });

  it('lands late once the wait is over, and lays the page out in full again when released', () => {
    const { result, rerender } = renderHook(({ check }: { check: SyncCheck }) => useLanding(true, check), {
      initialProps: { check: 'pending' as SyncCheck },
    });
    act(() => void vi.advanceTimersByTime(LANDING_WAIT_MS - 1));
    expect(shape(result.current)).toEqual({ landed: false, late: false });
    act(() => void vi.advanceTimersByTime(1));
    expect(shape(result.current)).toEqual({ landed: true, late: true });
    rerender({ check: 'complete' });
    expect(shape(result.current)).toEqual({ landed: true, late: true });
    act(() => result.current.release());
    expect(shape(result.current)).toEqual({ landed: true, late: false });
  });
});
