import { defineMessages, useIntl } from 'react-intl';
import type { KeyValueItem } from '../../ui/KeyValueList';

export const SIM_VALUES = defineMessages<{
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

export const SIM_MESSAGES = defineMessages({
  title: { id: 'device.simInventory.title', defaultMessage: 'SIM inventory' },
  unknownCarrier: { id: 'device.simInventory.unknownCarrier', defaultMessage: 'Unknown carrier' },
  esim: { id: 'device.simInventory.esim', defaultMessage: 'eSIM' },
  physical: { id: 'device.simInventory.physical', defaultMessage: 'Physical SIM' },
  unknownType: { id: 'device.simInventory.unknownType', defaultMessage: 'Unknown type' },
  unavailable: { id: 'device.simInventory.unavailable', defaultMessage: 'Unavailable' },
});

type SimRecord = {
  iccid?: unknown;
  slotIndex?: unknown;
  carrierName?: unknown;
  embedded?: unknown;
};

function nonBlankString(value: unknown): string | undefined {
  if (typeof value !== 'string') return undefined;
  const trimmed = value.trim();
  return trimmed ? trimmed : undefined;
}

function SimInventoryLabel({ sim, index }: { sim: SimRecord; index: number }) {
  const intl = useIntl();
  const slot =
    typeof sim.slotIndex === 'number' && Number.isInteger(sim.slotIndex) && sim.slotIndex >= 0
      ? intl.formatMessage(SIM_VALUES.slot, { number: sim.slotIndex + 1 })
      : intl.formatMessage(SIM_VALUES.sim, { number: index + 1 });
  const carrier = nonBlankString(sim.carrierName) ?? intl.formatMessage(SIM_MESSAGES.unknownCarrier);
  const kind = intl.formatMessage(
    sim.embedded === true ? SIM_MESSAGES.esim : sim.embedded === false ? SIM_MESSAGES.physical : SIM_MESSAGES.unknownType,
  );
  return <span className="v2-siminv__label">{intl.formatMessage(SIM_VALUES.label, { slot, carrier, kind })}</span>;
}

function SimInventoryIccid({ iccid }: { iccid: unknown }) {
  const intl = useIntl();
  return intl.formatMessage(SIM_VALUES.iccid, {
    iccid: nonBlankString(iccid) ?? intl.formatMessage(SIM_MESSAGES.unavailable),
  });
}

export function simInventoryItems(subscriptions: unknown): KeyValueItem[] {
  if (!Array.isArray(subscriptions)) return [];

  return subscriptions.map((entry, index) => {
    const sim: SimRecord = entry && typeof entry === 'object' && !Array.isArray(entry) ? (entry as SimRecord) : {};
    return {
      key: `sim-${index}`,
      label: <SimInventoryLabel sim={sim} index={index} />,
      value: <SimInventoryIccid iccid={sim.iccid} />,
      mono: true,
    };
  });
}
