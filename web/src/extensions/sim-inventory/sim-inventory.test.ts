import { describe, expect, it } from 'vitest';
import extension from './index';

import type { DeviceRailGroupContribution } from '@mdmesh/console';

function getGroup(): DeviceRailGroupContribution {
  const group = extension.contributions.find(
    (c) => c.slot === 'device.railGroup'
  );

  if (!group || group.slot !== 'device.railGroup') {
    throw new Error('SIM inventory rail group not registered');
  }

  return group;
}

const group = getGroup();

function rows(simSubscriptions: unknown) {
  const device = {
    telemetry: {
      identity: { simSubscriptions },
    },
  } as unknown as Parameters<typeof group.items>[0];

  return group.items(device);
}

describe('SIM inventory extension', () => {
  it('registers an independent console extension', () => {
    expect(extension.id).toBe('sim-inventory');
    expect(extension.apiVersion).toBe(1);
    expect(group.id).toBe('sim-inventory');
  });

  it('shows a physical SIM and its ICCID', () => {
    const result = rows([
      {
        slotIndex: 0,
        iccid: '8939012345678901234',
        carrierName: 'Test Operator',
        embedded: false,
      },
    ]);

    expect(result).toHaveLength(1);
    expect(result[0].label).toContain('Slot 1');
    expect(result[0].label).toContain('Physical SIM');
    expect(result[0].value).toContain('8939012345678901234');
  });

  it('shows two independent subscriptions', () => {
    const result = rows([
      { slotIndex: 0, iccid: '8939012345678901234' },
      { slotIndex: 1, iccid: '8939098765432101234' },
    ]);

    expect(result).toHaveLength(2);
    expect(result[0].label).toContain('Slot 1');
    expect(result[1].label).toContain('Slot 2');
  });

  it('identifies an eSIM', () => {
    const result = rows([
      { slotIndex: 1, embedded: true, carrierName: 'eSIM Test' },
    ]);

    expect(result[0].label).toContain('eSIM');
    expect(result[0].value).toContain('Unavailable');
  });

  it('handles unavailable identity information', () => {
    expect(rows(null)).toEqual([]);
    expect(rows(undefined)).toEqual([]);
    expect(rows([])).toEqual([]);
  });

  it('handles missing subscription fields', () => {
    const result = rows([{}]);

    expect(result[0].label).toContain('SIM 1');
    expect(result[0].label).toContain('Unknown carrier');
    expect(result[0].value).toContain('Unavailable');
  });
});
