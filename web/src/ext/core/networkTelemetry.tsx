import { FormattedMessage, useIntl } from 'react-intl';
import type { TelemetrySnapshot } from '../../api/telemetry';
import {
  formatDnsServers,
  macRandomizationLabel,
  NETWORK_TELEMETRY_LABELS,
  nonBlankString,
  normalizeMac,
} from '../../data/networkTelemetry';
import { teleObj } from '../../pages/deviceDetailFormat';
import type { KeyValueItem } from '../../ui/KeyValueList';

function MacRandomizationValue({ token }: { token: string }) {
  const intl = useIntl();
  return macRandomizationLabel(token, intl) ?? token;
}

/**
 * High-signal Wi-Fi MAC and network link rows for the core Device Detail rail.
 * Keeps the rail compact and scannable while full radio diagnostics remain on the Telemetry tab.
 */
export function networkLinkRailItems(telemetry?: TelemetrySnapshot | null): KeyValueItem[] {
  if (!telemetry || typeof telemetry !== 'object') return [];
  const idn = teleObj(telemetry.identity);
  const dyn = teleObj(telemetry.dynamic);
  const items: KeyValueItem[] = [];

  const wifiMac = normalizeMac(idn.wifiMac);
  if (wifiMac) {
    items.push({
      key: 'wifiMac',
      label: <FormattedMessage {...NETWORK_TELEMETRY_LABELS.wifiMac} />,
      value: wifiMac,
      mono: true,
    });
  }

  const randomizedMac = normalizeMac(dyn.wifiRandomizedMac);
  if (randomizedMac) {
    items.push({
      key: 'wifiRandomizedMac',
      label: <FormattedMessage {...NETWORK_TELEMETRY_LABELS.wifiRandomizedMac} />,
      value: randomizedMac,
      mono: true,
    });
  }

  const randomization = nonBlankString(dyn.wifiMacRandomization);
  if (randomization) {
    items.push({
      key: 'wifiMacRandomization',
      label: <FormattedMessage {...NETWORK_TELEMETRY_LABELS.wifiMacRandomization} />,
      value: <MacRandomizationValue token={randomization} />,
    });
  }

  if (dyn.vpnActive === true) {
    items.push({
      key: 'vpnActive',
      label: <FormattedMessage {...NETWORK_TELEMETRY_LABELS.vpn} />,
      value: <FormattedMessage {...NETWORK_TELEMETRY_LABELS.vpnActive} />,
    });
  }

  const ipv6 = nonBlankString(dyn.ipv6Address);
  if (ipv6) {
    items.push({
      key: 'ipv6Address',
      label: <FormattedMessage {...NETWORK_TELEMETRY_LABELS.ipv6} />,
      value: ipv6,
      mono: true,
    });
  }

  const gateway = nonBlankString(dyn.gateway);
  if (gateway) {
    items.push({
      key: 'gateway',
      label: <FormattedMessage {...NETWORK_TELEMETRY_LABELS.gateway} />,
      value: gateway,
      mono: true,
    });
  }

  const dns = formatDnsServers(dyn.dnsServers);
  if (dns) {
    items.push({
      key: 'dnsServers',
      label: <FormattedMessage {...NETWORK_TELEMETRY_LABELS.dns} />,
      value: dns,
      mono: true,
    });
  }

  return items;
}
