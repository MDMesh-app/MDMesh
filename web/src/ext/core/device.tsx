// Core's device tabs and rail groups. Their bodies need the device page's own state (dialogs, command history,
// location fixes) and code (the map, the action dialogs), which stay in the page's chunk: the page builds them and
// hands them over with the device value (withCoreParts), and the contributions here only pick theirs out. So core
// and extension tabs share one host: ordering, `requires`, the error boundary and the `?tab=` URL.
import type { ReactNode } from 'react';
import { defineMessages, FormattedMessage, useIntl } from 'react-intl';
import { IconApps, IconControl, IconHistory, IconPin, IconPulse } from '../../ui/icons';
import type { KeyValueItem } from '../../ui/KeyValueList';
import { coreComponent, type DeviceContextValue, type DeviceRailGroupContribution, type DeviceTabContribution } from '../types';
import { useDevice } from '../useDevice';
import { ORDER } from './order';

type CoreTab = keyof typeof ORDER.deviceTab;
type CoreRailGroup = keyof typeof ORDER.deviceRailGroup;

/**
 * What the page builds for core's own contributions. Page-private: not part of `useDevice()`'s value. It is found
 * by the device value rather than through a context because rail groups' `items` are plain functions, not components.
 */
export interface CoreDeviceParts {
  tabs: Record<CoreTab, ReactNode>;
  rail: Record<CoreRailGroup, KeyValueItem[]>;
  /** Activity's count: events and commands of the last 24 hours. */
  activityCount: string | undefined;
}

// Kept beside the value, not on it: nothing an extension gets from useDevice() (reflection or a spread included)
// leads to them. Hosts pass on the very object the page provides, so the lookup finds it.
const PARTS = new WeakMap<DeviceContextValue, CoreDeviceParts>();

/** A copy of the device value that core's contributions find their parts for, frozen as every contribution shares it. */
export function withCoreParts(value: DeviceContextValue, parts: CoreDeviceParts): DeviceContextValue {
  const copy = Object.freeze({ ...value });
  PARTS.set(copy, parts);
  return copy;
}

const partsOf = (device: DeviceContextValue) => PARTS.get(device);

function coreTab(id: CoreTab, label: string, icon: DeviceTabContribution['icon']): DeviceTabContribution {
  function CoreTabBody() {
    return partsOf(useDevice())?.tabs[id] ?? null;
  }
  return { slot: 'device.tab', id, order: ORDER.deviceTab[id], label, icon, component: coreComponent(CoreTabBody) };
}

function coreRailGroup(id: CoreRailGroup, title: string): DeviceRailGroupContribution {
  return { slot: 'device.railGroup', id, order: ORDER.deviceRailGroup[id], title, items: (d) => partsOf(d)?.rail[id] ?? [] };
}

const SIM_VALUES = defineMessages<{
  slot: { number: number };
  sim: { number: number };
  label: { slot: string; carrier: string; kind: string };
  iccid: { iccid: string };
}>({
  slot: { id: 'device.simInventory.slot', defaultMessage: 'Slot {number}' },
  sim: { id: 'device.simInventory.sim', defaultMessage: 'SIM {number}' },
  label: { id: 'device.simInventory.label', defaultMessage: '{slot} · {carrier} · {kind}' },
  iccid: { id: 'device.simInventory.iccid', defaultMessage: 'ICCID: {iccid}' },
});

const SIM_MESSAGES = defineMessages({
  title: { id: 'device.simInventory.title', defaultMessage: 'SIM inventory' },
  unknownCarrier: { id: 'device.simInventory.unknownCarrier', defaultMessage: 'Unknown carrier' },
  esim: { id: 'device.simInventory.esim', defaultMessage: 'eSIM' },
  physical: { id: 'device.simInventory.physical', defaultMessage: 'Physical SIM' },
  unknownType: { id: 'device.simInventory.unknownType', defaultMessage: 'Unknown type' },
  unavailable: { id: 'device.simInventory.unavailable', defaultMessage: 'Unavailable' },
});

/** Core titles can be messages; the public extension rail-group contract still takes a string. */
export function coreDeviceRailTitle(group: DeviceRailGroupContribution): ReactNode {
  return group.id === 'sim-inventory' ? <FormattedMessage {...SIM_MESSAGES.title} /> : group.title;
}

type SimRecord = {
  iccid?: unknown;
  slotIndex?: unknown;
  carrierName?: unknown;
  embedded?: unknown;
};

function nonBlankString(value: unknown): string | undefined {
  return typeof value === 'string' && value.trim() ? value : undefined;
}

function SimInventoryLabel({ sim, index }: { sim: SimRecord; index: number }) {
  const intl = useIntl();
  const slot = typeof sim.slotIndex === 'number' && Number.isInteger(sim.slotIndex) && sim.slotIndex >= 0
    ? intl.formatMessage(SIM_VALUES.slot, { number: sim.slotIndex + 1 })
    : intl.formatMessage(SIM_VALUES.sim, { number: index + 1 });
  const carrier = nonBlankString(sim.carrierName) ?? intl.formatMessage(SIM_MESSAGES.unknownCarrier);
  const kind = intl.formatMessage(
    sim.embedded === true ? SIM_MESSAGES.esim : sim.embedded === false ? SIM_MESSAGES.physical : SIM_MESSAGES.unknownType,
  );
  return intl.formatMessage(SIM_VALUES.label, { slot, carrier, kind });
}

function SimInventoryIccid({ iccid }: { iccid: unknown }) {
  const intl = useIntl();
  return intl.formatMessage(SIM_VALUES.iccid, { iccid: nonBlankString(iccid) ?? intl.formatMessage(SIM_MESSAGES.unavailable) });
}

function simInventoryRows({ telemetry }: DeviceContextValue): KeyValueItem[] {
  const subscriptions = telemetry?.identity?.simSubscriptions;
  if (!Array.isArray(subscriptions)) return [];

  return subscriptions.map((entry, index) => {
    const sim: SimRecord = entry && typeof entry === 'object' && !Array.isArray(entry) ? entry as SimRecord : {};
    return {
      key: `sim-${index}`,
      label: <SimInventoryLabel sim={sim} index={index} />,
      value: <SimInventoryIccid iccid={sim.iccid} />,
      mono: true,
    };
  });
}

/** Every role sees them: the reads they show need no permission (the server checks edit_devices on each action). */
export const CORE_DEVICE_TABS: readonly DeviceTabContribution[] = [
  coreTab('control', 'Control', IconControl),
  coreTab('telemetry', 'Telemetry', IconPulse),
  coreTab('apps', 'Apps', IconApps),
  { ...coreTab('activity', 'Activity', IconHistory), count: (d) => partsOf(d)?.activityCount },
  coreTab('location', 'Location', IconPin),
];

export const CORE_DEVICE_RAIL: readonly DeviceRailGroupContribution[] = [
  coreRailGroup('status', 'Status'),
  coreRailGroup('location', 'Location'),
  coreRailGroup('hardware', 'Hardware'),
  coreRailGroup('network', 'Network'),
  {
    slot: 'device.railGroup',
    id: 'sim-inventory',
    order: ORDER.deviceRailGroup.network + 50,
    title: SIM_MESSAGES.title.defaultMessage,
    items: simInventoryRows,
  },
  coreRailGroup('management', 'Management'),
];
