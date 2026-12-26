// "Used in" asked again on coming back to the browser tab: the orders of events the page tests can't hold still.
import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Application } from '../api/applications';
import { useUsedIn } from './appsModel';

interface Call {
  id: number;
  answer: (...names: string[]) => void;
  fail: () => void;
}
let pending: Call[] = [];
let asked = 0;

vi.mock('../api/applications', async (original) => ({
  ...(await original<object>()),
  getAppConfigLinks: (id: number) =>
    new Promise((resolve, reject) => {
      asked++;
      pending.push({
        id,
        answer: (...names) => resolve(names.map((configurationName, i) => ({ id: i + 1, configurationId: i + 1, configurationName }))),
        fail: () => reject(new Error('down')),
      });
    }),
}));

beforeEach(() => {
  pending = [];
  asked = 0;
});
afterEach(() => vi.restoreAllMocks());

/** Settles every open request, and those that follow, with `settle`. */
async function settleAll(settle: (call: Call) => void) {
  while (pending.length > 0) await act(async () => pending.splice(0).forEach(settle));
}

const comeBack = () => act(async () => void document.dispatchEvent(new Event('visibilitychange')));

/** The hook with `count` apps, each already known to be used in Lobby. */
async function open(count: number) {
  const apps = Array.from({ length: count }, (_, i) => ({ id: i + 1, deletionProhibited: true }) as Application);
  const hook = renderHook(({ active }) => useUsedIn(apps, active), { initialProps: { active: true } });
  await settleAll((c) => c.answer('Lobby'));
  asked = 0;
  return hook;
}

describe('useUsedIn on coming back to the browser tab', () => {
  it('asks once more when someone comes back again before the answer is in', async () => {
    const { result } = await open(1);
    await comeBack();
    await comeBack();
    expect(asked).toBe(1);
    await act(async () => pending.splice(0).forEach((c) => c.answer('Lobby')));
    expect(asked).toBe(2);
    await settleAll((c) => c.answer());
    expect(result.current.usedIn[1]).toEqual([]);
    expect(asked).toBe(2);
  });

  it('asks on opening the Library after coming back on another source tab', async () => {
    const { rerender } = await open(1);
    rerender({ active: false });
    await comeBack();
    expect(asked).toBe(0);
    await act(async () => rerender({ active: true }));
    expect(asked).toBe(1);
    await settleAll((c) => c.answer('Lobby'));
  });

  it('shows a failure, not loading for ever, for an app whose links changed while it waited its turn', async () => {
    const { result } = await open(6);
    await comeBack();
    expect(pending.map((c) => c.id)).not.toContain(6);
    await act(async () => result.current.invalidate(6));
    await settleAll((c) => (c.id === 6 ? c.fail() : c.answer('Lobby')));
    expect(result.current.usedIn[6]).toBe('error');
    expect(result.current.usedIn[1]).toEqual(['Lobby']);
  });
});
