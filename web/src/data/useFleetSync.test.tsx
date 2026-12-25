// The order answers come in. Two questions about one device can be out at once (Sync now during the check, or before the
// summary has answered), and the one asked last has the last word. Each request here is answered by hand.
import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { DeviceView } from '../api/devices';
import { ATTENTION_PROBE_CAP } from './fleetHealth';
import { useFleetSync } from './useFleetSync';
import { LANDING_WAIT_MS, useLanding } from './useLanding';

interface Question {
  answer: (data: unknown) => Promise<void>;
  fail: () => Promise<void>;
}
/** Every request so far: the summary's under "summary", a device's under its number. */
let asked: Record<string, Question[]> = {};
function question(what: string) {
  return new Promise((resolve, reject) => {
    (asked[what] ??= []).push({
      answer: (data) => act(async () => resolve(data)),
      fail: () => act(async () => reject(new Error('no answer'))),
    });
  });
}
vi.mock('../api/configSync', async (original) => ({
  ...(await original<typeof import('../api/configSync')>()),
  getSyncSummary: () => question('summary'),
  getConfigStatus: (number: string) => question(number),
}));

const device = (id: number, more: Partial<DeviceView> = {}) =>
  ({ id, number: `D-${id}`, configurationId: 3, lastUpdate: Date.now(), ...more }) as DeviceView;
const OFFLINE = { lastUpdate: Date.now() - 48 * 3600_000 };
const summary = (outOfSync: number) => [
  { configurationId: 3, total: 1, inSync: 1 - outOfSync, outOfSync, unsupported: 0, neverSeen: 0, deferred: 0 },
];
const status = (inSync: boolean) => ({
  configurationId: 3, currentRevision: 'b', appliedRevision: inSync ? 'b' : 'a', inSync, supported: true,
  lastCommand: { id: 5, status: 'done' },
});

function setup(devices: DeviceView[], visible = devices) {
  const { result, rerender } = renderHook(
    (p: { devices: DeviceView[]; visible: DeviceView[] }) => {
      const sync = useFleetSync(p.devices, false, p.visible);
      return { ...sync, landing: useLanding(true, sync.check) };
    },
    { initialProps: { devices, visible } },
  );
  return {
    now: () => result.current,
    says: (d: DeviceView) => result.current.syncOf(d)?.label,
    syncNow: (d: DeviceView) => act(() => result.current.refresh(d)),
    reload: (next: DeviceView[], shown = next) => rerender({ devices: next, visible: shown }),
  };
}

beforeEach(() => {
  asked = {};
});
afterEach(() => vi.useRealTimers());

describe('two questions about one device', () => {
  /** The check has asked D-1, and Sync now asks it again. */
  async function both() {
    const d = device(1);
    const fleet = setup([d]);
    await asked.summary[0].answer(summary(1));
    fleet.syncNow(d);
    const [check, syncNow] = asked['D-1'];
    return { d, fleet, check, syncNow };
  }

  it('an older failure doesn’t erase the newer answer', async () => {
    const { d, fleet, check, syncNow } = await both();
    await syncNow.answer(status(false));
    expect(fleet.says(d)).toBe('Out of sync');
    await check.fail();
    expect(fleet.says(d)).toBe('Out of sync');
    expect(fleet.now().askFailed(d)).toBe(false);
    expect(fleet.now().check).toBe('complete');
  });

  it('an older answer doesn’t replace the newer one', async () => {
    const { d, fleet, check, syncNow } = await both();
    await syncNow.answer(status(false));
    await check.answer(status(true));
    expect(fleet.says(d)).toBe('Out of sync');
  });

  it('an older answer doesn’t replace the newer failure', async () => {
    const d = device(1);
    const fleet = setup([d]);
    fleet.syncNow(d);
    await asked.summary[0].answer(summary(1));
    const [syncNow, check] = asked['D-1'];
    await check.fail();
    await syncNow.answer(status(true));
    expect(fleet.says(d)).toBeUndefined();
    expect(fleet.now().askFailed(d)).toBe(true);
  });

  it('a Sync now that fails changes nothing, so the check’s answer still counts', async () => {
    const { d, fleet, check, syncNow } = await both();
    await syncNow.fail();
    await check.answer(status(true));
    expect(fleet.says(d)).toBe('In sync');
  });
});

describe('a Sync now that answers after its device moved', () => {
  it('asks about the device in its new configuration, not the one the row had', async () => {
    const row = device(1);
    const fleet = setup([row]);
    await asked.summary[0].answer(summary(1));
    await asked['D-1'][0].answer(status(false));
    // While the wake is out, the list comes back with D-1 in another configuration, and the check asks about it.
    const moved = device(1, { configurationId: 4 });
    fleet.reload([moved]);
    await asked.summary[1].answer([{ ...summary(1)[0], configurationId: 4 }]);
    const check = asked['D-1'][1];
    fleet.syncNow(row);
    await asked['D-1'][2].answer({ ...status(true), configurationId: 4 });
    await check.answer({ ...status(false), configurationId: 4 });
    expect(fleet.says(moved)).toBe('In sync');
  });

  it('asks nothing about a device the list no longer has', async () => {
    const row = device(1);
    const fleet = setup([row]);
    fleet.reload([]);
    fleet.syncNow(row);
    expect(asked['D-1']).toBeUndefined();
  });
});

describe('the summary and a device asked after it', () => {
  it.each([
    ['calls its configuration clean', device(1), () => asked.summary[0].answer(summary(0))],
    ['says nothing of a device that isn’t asked again', device(1, OFFLINE), () => asked.summary[0].answer(summary(1))],
    ['fails', device(1, OFFLINE), () => asked.summary[0].fail()],
  ])('keeps the device’s own answer when the summary then %s', async (_what, d, summaryEnds) => {
    const fleet = setup([d], []);
    fleet.syncNow(d);
    await asked['D-1'][0].answer(status(false));
    await summaryEnds();
    expect(fleet.says(d)).toBe('Out of sync');
  });

  it('forgets an answer from before a summary that fails, and keeps one from after it', async () => {
    const before = device(1);
    const after = device(2);
    const fleet = setup([before, after], []);
    await asked.summary[0].answer(summary(1));
    await asked['D-1'][0].answer(status(false));
    await asked['D-2'][0].answer(status(false));
    fleet.reload([{ ...before }, { ...after }], []);
    fleet.syncNow(after);
    await asked['D-2'][1].answer(status(true));
    expect(fleet.says(before)).toBe('Out of sync');
    await asked.summary[1].fail();
    expect(fleet.says(before)).toBeUndefined();
    expect(fleet.says(after)).toBe('In sync');
  });
});

describe('when every answer is in', () => {
  it('waits for the rows on screen beyond the checked devices too, but holds the first landing for its second only', async () => {
    vi.useFakeTimers();
    const fleetList = Array.from({ length: ATTENTION_PROBE_CAP + 1 }, (_, i) => device(i + 1));
    const beyond = fleetList[ATTENTION_PROBE_CAP];
    const fleet = setup(fleetList, [beyond]);
    await asked.summary[0].answer(summary(1));
    for (const d of fleetList.slice(0, ATTENTION_PROBE_CAP)) await asked[d.number][0].answer(status(true));
    expect(fleet.now().asking).toBe(true);
    expect(fleet.now().check).toBe('pending');

    act(() => void vi.advanceTimersByTime(LANDING_WAIT_MS - 1));
    expect(fleet.now().landing.landed).toBe(false);
    act(() => void vi.advanceTimersByTime(1));
    expect(fleet.now().landing).toMatchObject({ landed: true, late: true });

    await asked[beyond.number][0].answer(status(false));
    expect(fleet.now().asking).toBe(false);
    expect(fleet.now().check).toBe('complete');
  });
});
