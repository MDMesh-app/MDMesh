// The /update/status poll is fast (3 s) while something the console waits on runs, and idle otherwise.
import { act, cleanup, render } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { SupervisorProvider } from './useSupervisor';

const polls = async (supervisorUpdate: unknown) => {
  const fetchMock = vi.fn(async () => new Response(JSON.stringify({ current: '0.7.0', apply: null, supervisorUpdate })));
  vi.stubGlobal('fetch', fetchMock);
  vi.useFakeTimers();
  render(<SupervisorProvider>{null}</SupervisorProvider>);
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
  const first = fetchMock.mock.calls.length;
  await act(async () => { await vi.advanceTimersByTimeAsync(3000); });
  return fetchMock.mock.calls.length - first;
};

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('SupervisorProvider poll', () => {
  it('polls every 3 s while the supervisor updates itself', async () => {
    expect(await polls({ state: 'running', from: '0.7.0', to: '0.7.1', at: 1 })).toBe(1);
  });

  it('polls every 3 s while it decides whether to, right after an update', async () => {
    expect(await polls({ state: 'pending' })).toBe(1);
  });

  it('stays idle once that update has ended', async () => {
    expect(await polls({ state: 'failed', from: '0.7.0', to: '0.7.1', at: 1, error: 'x' })).toBe(0);
  });
});
