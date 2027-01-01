import { screen, within } from '@testing-library/react';
import { IntlProvider } from 'react-intl';
import { describe, expect, it } from 'vitest';
import { TelemetryTab } from '../../pages/DeviceDetailTabs';
import { render } from '../../test/render';
import { KeyValueGroup } from '../../ui/KeyValueList';
import type { DeviceContextValue } from '../types';
import { CORE_DEVICE_RAIL, coreDeviceRailTitle } from './device';
import { CORE_EXTENSION } from './index';
import { ORDER } from './order';

function getGroup() {
  const group = CORE_DEVICE_RAIL.find((item) => item.id === 'sim-inventory');
  if (!group) throw new Error('SIM inventory core rail group not registered');
  return group;
}

const group = getGroup();

function rows(simSubscriptions: unknown) {
  return group.items({ telemetry: { identity: { simSubscriptions } } } as unknown as DeviceContextValue);
}

function inventory(simSubscriptions: unknown) {
  return <KeyValueGroup title={coreDeviceRailTitle(group)} items={rows(simSubscriptions)} />;
}

describe('SIM inventory core rail group', () => {
  it('registers in core between Network and Management', () => {
    expect(CORE_EXTENSION.contributions).toContain(group);
    expect(group.order).toBeGreaterThan(ORDER.deviceRailGroup.network);
    expect(group.order).toBeLessThan(ORDER.deviceRailGroup.management);
  });

  it('shows a physical SIM and preserves the ICCID as text', () => {
    render(inventory([{ slotIndex: 0, iccid: '0012345678901234567', carrierName: 'Test Operator', embedded: false }]));
    expect(screen.getByText('SIM inventory')).toBeTruthy();
    expect(screen.getByText('Slot 1 · Test Operator · Physical SIM').classList.contains('v2-siminv__label')).toBe(true);
    expect(screen.getByText('ICCID: 0012345678901234567').classList.contains('is-mono')).toBe(true);
  });

  it('shows two independent subscriptions and identifies an eSIM', () => {
    render(
      inventory([
        { slotIndex: 0, iccid: '8939012345678901234', carrierName: 'A', embedded: false },
        { slotIndex: 1, iccid: '8939098765432101234', carrierName: 'B', embedded: true },
      ]),
    );
    expect(screen.getByText('Slot 1 · A · Physical SIM')).toBeTruthy();
    expect(screen.getByText('Slot 2 · B · eSIM')).toBeTruthy();
    expect(screen.getByText('ICCID: 8939012345678901234')).toBeTruthy();
    expect(screen.getByText('ICCID: 8939098765432101234')).toBeTruthy();
  });

  it('omits rows when telemetry or subscriptions are unavailable', () => {
    expect(rows(null)).toEqual([]);
    expect(rows(undefined)).toEqual([]);
    expect(rows([])).toEqual([]);
    expect(rows({})).toEqual([]);
    expect(group.items({ telemetry: null } as unknown as DeviceContextValue)).toEqual([]);
    expect(group.items({ telemetry: {} } as unknown as DeviceContextValue)).toEqual([]);
  });

  it('handles missing and malformed subscription fields', () => {
    render(inventory([{}, { slotIndex: -1, carrierName: ' ', embedded: 'false', iccid: 123 }, null]));
    for (const n of [1, 2, 3]) {
      expect(screen.getByText(`SIM ${n} · Unknown carrier · Unknown type`)).toBeTruthy();
    }
    expect(screen.getAllByText('ICCID: Unavailable')).toHaveLength(3);
  });

  it('uses the active locale for the title and rows, without translating carrier names or identifiers', () => {
    render(
      <IntlProvider
        locale="de"
        defaultLocale="en"
        messages={{
          'device.simInventory.title': 'SIM-Inventar',
          'device.simInventory.slot': 'Steckplatz {number}',
          'device.simInventory.physical': 'Physische SIM',
          'device.simInventory.label': '{carrier}: {slot} ({kind})',
          'device.simInventory.iccid': 'Kennung: {iccid}',
        }}
      >
        {inventory([{ slotIndex: 1, carrierName: 'Test Operator', embedded: false, iccid: '0012345678901234567' }])}
      </IntlProvider>,
    );
    expect(screen.getByText('SIM-Inventar')).toBeTruthy();
    expect(screen.getByText('Test Operator: Steckplatz 2 (Physische SIM)')).toBeTruthy();
    expect(screen.getByText('Kennung: 0012345678901234567')).toBeTruthy();
  });
});

describe('SIM inventory in the Telemetry tab', () => {
  it('renders a dedicated SIM inventory card without leaking raw JSON into Other', () => {
    render(
      <TelemetryTab
        loaded
        telemetry={{
          hardware: { model: 'TC52' },
          identity: {
            iccid: ['8939012345678901234'],
            simSubscriptions: [
              { slotIndex: 0, carrierName: 'Test Operator', embedded: false, iccid: '8939012345678901234' },
              { slotIndex: 1, carrierName: 'Backup eSIM', embedded: true, iccid: null },
            ],
          },
        }}
      />,
    );
    const simCard = screen.getByRole('region', { name: 'SIM inventory' });
    expect(within(simCard).getByText('Slot 1 · Test Operator · Physical SIM')).toBeTruthy();
    expect(within(simCard).getByText('ICCID: 8939012345678901234')).toBeTruthy();
    expect(within(simCard).getByText('Slot 2 · Backup eSIM · eSIM')).toBeTruthy();
    expect(within(simCard).getByText('ICCID: Unavailable')).toBeTruthy();
    expect(screen.queryByRole('region', { name: 'Other' })).toBeNull();
  });

  it('omits the SIM inventory card and Other when simSubscriptions is empty or absent', () => {
    render(
      <TelemetryTab
        loaded
        telemetry={{
          hardware: { model: 'TC52' },
          identity: { serial: 'SN-1', simSubscriptions: [] },
        }}
      />,
    );
    expect(screen.queryByRole('region', { name: 'SIM inventory' })).toBeNull();
    expect(screen.queryByRole('region', { name: 'Other' })).toBeNull();
    expect(screen.getByRole('region', { name: 'Identity' })).toBeTruthy();
  });
});
