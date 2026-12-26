// The /update/status poll is fast (3 s) while something the console waits on runs, and idle otherwise.
import { act, cleanup, render } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { UpdateStatus } from '../api/updates';
import { updateOffer } from './updateStatus';
import { SupervisorProvider, useSupervisor } from './useSupervisor';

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

describe('SupervisorProvider on a public answer (the session ended: an update recreated the server)', () => {
  const MIN30 = 30 * 60 * 1000;
  const run = { trigger: 'manual', startedAt: 100, finishedAt: null, fromVersion: '0.7.0', toVersion: '0.7.1' };
  const pub = (apply: unknown, current = '0.7.0') => ({ view: 'public', applySupported: true, current, apply });
  // Answers the polls in turn; `step(ms)` moves the clock on and returns what the console holds.
  const play = (answers: unknown[]) => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify(answers.shift())));
    vi.stubGlobal('fetch', fetchMock);
    vi.useFakeTimers();
    let seen: UpdateStatus | null = null;
    const Probe = () => {
      seen = useSupervisor().status;
      return null;
    };
    render(<SupervisorProvider><Probe /></SupervisorProvider>);
    return async (ms: number) => {
      await act(async () => { await vi.advanceTimersByTimeAsync(ms); });
      return seen;
    };
  };

  it('an update that worked: the new version, its run done, no offer; a Roll back then offers the release again', async () => {
    const full = { current: '0.7.0', latest: '0.7.1', updateAvailable: true, missedSecurity: ['0.7.1'], blocked: null,
      supervisorUpdate: null, apply: { ...run, phase: 'pull', error: null } };
    const back = { phase: 'rolled_back', trigger: 'rollback', startedAt: 300, finishedAt: 400, fromVersion: '0.7.1', toVersion: '0.7.0' };
    const step = play([full, pub({ ...run, phase: 'done', finishedAt: 200 }, '0.7.1'), pub(back)]);
    expect(updateOffer(await step(0))).toMatchObject({ kind: 'ready', latest: '0.7.1' });
    const after = await step(3000); // running: the fast poll
    expect(after).toMatchObject({ current: '0.7.1', latest: '0.7.1', missedSecurity: [],
      apply: { phase: 'done', finishedAt: 200, error: null } });
    expect(updateOffer(after)).toBeNull();
    const rolled = await step(30 * 60 * 1000); // a Roll back from /recovery
    expect(rolled).toMatchObject({ current: '0.7.0', apply: { ...back, error: null } });
    expect(updateOffer(rolled)).toMatchObject({ kind: 'ready', latest: '0.7.1' });
  });

  it('a run keeps its error while the same; a finished one stays once hidden; a running one gives way', async () => {
    const error = 'the health check failed';
    const failed = { ...run, phase: 'failed', finishedAt: 200 };
    const full = { current: '0.7.0', latest: '0.7.1', updateAvailable: true, supervisorUpdate: null, apply: { ...failed, error } };
    const auto = { ...run, phase: 'pull', trigger: 'auto', startedAt: 300 };
    const next = { ...auto, startedAt: 400 };
    const step = play([full, pub(failed), pub(null), pub(auto), pub(failed), pub(next), pub(null)]);
    await step(0);
    expect(await step(MIN30)).toMatchObject({ updateAvailable: true, apply: { ...failed, error } }); // the same run
    expect(await step(MIN30)).toMatchObject({ apply: { ...failed, error } }); // 15 minutes on, hidden: it stays
    expect(await step(MIN30)).toMatchObject({ apply: { ...auto, error: null } }); // a newer run
    expect(await step(3000)).toMatchObject({ apply: { ...failed, error: null } }); // refused: the older run is back
    expect(await step(MIN30)).toMatchObject({ apply: { ...next, error: null } });
    expect((await step(3000))?.apply).toBeNull(); // the supervisor restarted mid-run
  });
});
