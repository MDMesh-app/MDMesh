// Network telemetry formatting and shared-vector validation (proto/vectors/network-telemetry.json).
import { defineMessages, type IntlShape, type MessageDescriptor } from 'react-intl';

const MAC_RE = /^[0-9a-f]{2}(:[0-9a-f]{2}){5}$/;
const PLACEHOLDER_MACS = new Set(['02:00:00:00:00:00', '00:00:00:00:00:00', 'ff:ff:ff:ff:ff:ff']);

/** Canonical lowercase colon-separated MAC, or undefined for malformed, zero, broadcast, or Android sentinel values. */
export function normalizeMac(raw: unknown): string | undefined {
  if (typeof raw !== 'string') return undefined;
  const candidate = raw.trim().toLowerCase();
  return MAC_RE.test(candidate) && !PLACEHOLDER_MACS.has(candidate) ? candidate : undefined;
}

/** Non-empty trimmed string, ignoring non-string or blank values. */
export function nonBlankString(raw: unknown): string | undefined {
  if (typeof raw !== 'string') return undefined;
  const trimmed = raw.trim();
  return trimmed ? trimmed : undefined;
}

/** Joins non-empty string DNS addresses from an array, ignoring malformed entries. */
export function formatDnsServers(raw: unknown): string | undefined {
  if (!Array.isArray(raw)) return undefined;
  const servers = raw.map(nonBlankString).filter((s): s is string => s !== undefined);
  return servers.length ? servers.join(', ') : undefined;
}

/** Wi-Fi channel frequency in MHz formatted with its radio band (e.g. "5 GHz (5180 MHz)"). */
export function wifiBandFrequency(mhz: number | undefined): string | undefined {
  if (mhz == null || !Number.isFinite(mhz) || mhz <= 0) return undefined;
  const rounded = Math.round(mhz);
  if (rounded >= 2400 && rounded <= 2500) return `2.4 GHz (${rounded} MHz)`;
  if (rounded >= 4900 && rounded < 5925) return `5 GHz (${rounded} MHz)`;
  if (rounded >= 5925 && rounded <= 7125) return `6 GHz (${rounded} MHz)`;
  if (rounded >= 57000 && rounded <= 71000) return `60 GHz (${rounded} MHz)`;
  return `${rounded} MHz`;
}

export const NETWORK_TELEMETRY_LABELS = defineMessages({
  groupTitle: { id: 'device.telemetry.networkTitle', defaultMessage: 'Network' },
  wifiMac: { id: 'device.telemetry.wifiMac', defaultMessage: 'Wi-Fi MAC' },
  wifiRandomizedMac: { id: 'device.telemetry.wifiRandomizedMac', defaultMessage: 'Randomized MAC' },
  wifiMacRandomization: { id: 'device.telemetry.wifiMacRandomization', defaultMessage: 'MAC randomization' },
  wifiBand: { id: 'device.telemetry.wifiBand', defaultMessage: 'Wi-Fi band' },
  wifiStandard: { id: 'device.telemetry.wifiStandard', defaultMessage: 'Wi-Fi standard' },
  wifiSecurity: { id: 'device.telemetry.wifiSecurity', defaultMessage: 'Wi-Fi security' },
  ipv6: { id: 'device.telemetry.ipv6', defaultMessage: 'IPv6' },
  gateway: { id: 'device.telemetry.gateway', defaultMessage: 'Gateway' },
  dns: { id: 'device.telemetry.dns', defaultMessage: 'DNS' },
  vpn: { id: 'device.telemetry.vpn', defaultMessage: 'VPN' },
  vpnActive: { id: 'device.telemetry.vpnActive', defaultMessage: 'Active' },
  vpnOff: { id: 'device.telemetry.vpnOff', defaultMessage: 'Off' },
  cellularNetwork: { id: 'device.telemetry.cellularNetwork', defaultMessage: 'Mobile network' },
});

export const MAC_RANDOMIZATION_MESSAGES = defineMessages({
  none: { id: 'device.telemetry.macRandomization.none', defaultMessage: 'Off (device MAC)' },
  persistent: { id: 'device.telemetry.macRandomization.persistent', defaultMessage: 'Persistent (per network)' },
  nonPersistent: { id: 'device.telemetry.macRandomization.nonPersistent', defaultMessage: 'Non-persistent (rotates)' },
  auto: { id: 'device.telemetry.macRandomization.auto', defaultMessage: 'Auto' },
});

export const WIFI_STANDARD_MESSAGES = defineMessages({
  legacy: { id: 'device.telemetry.wifiStandard.legacy', defaultMessage: 'Legacy (802.11a/b/g)' },
  '11n': { id: 'device.telemetry.wifiStandard.wifi4', defaultMessage: 'Wi-Fi 4 (802.11n)' },
  '11ac': { id: 'device.telemetry.wifiStandard.wifi5', defaultMessage: 'Wi-Fi 5 (802.11ac)' },
  '11ax': { id: 'device.telemetry.wifiStandard.wifi6', defaultMessage: 'Wi-Fi 6 (802.11ax)' },
  '11be': { id: 'device.telemetry.wifiStandard.wifi7', defaultMessage: 'Wi-Fi 7 (802.11be)' },
  '11ad': { id: 'device.telemetry.wifiStandard.wifi60', defaultMessage: 'Wi-Fi 60 GHz (802.11ad)' },
});

export const WIFI_SECURITY_MESSAGES = defineMessages({
  open: { id: 'device.telemetry.wifiSecurity.open', defaultMessage: 'Open' },
  wep: { id: 'device.telemetry.wifiSecurity.wep', defaultMessage: 'WEP' },
  wpa2Psk: { id: 'device.telemetry.wifiSecurity.wpa2Psk', defaultMessage: 'WPA2-Personal (PSK)' },
  wpa3Sae: { id: 'device.telemetry.wifiSecurity.wpa3Sae', defaultMessage: 'WPA3-Personal (SAE)' },
  eap: { id: 'device.telemetry.wifiSecurity.eap', defaultMessage: 'WPA2/WPA3-Enterprise (EAP)' },
  wpa3Enterprise: { id: 'device.telemetry.wifiSecurity.wpa3Enterprise', defaultMessage: 'WPA3-Enterprise' },
  wpa3Enterprise192: { id: 'device.telemetry.wifiSecurity.wpa3Enterprise192', defaultMessage: 'WPA3-Enterprise 192-bit' },
  owe: { id: 'device.telemetry.wifiSecurity.owe', defaultMessage: 'Enhanced Open (OWE)' },
  dpp: { id: 'device.telemetry.wifiSecurity.dpp', defaultMessage: 'Wi-Fi Easy Connect (DPP)' },
  wapiPsk: { id: 'device.telemetry.wifiSecurity.wapiPsk', defaultMessage: 'WAPI-PSK' },
  wapiCert: { id: 'device.telemetry.wifiSecurity.wapiCert', defaultMessage: 'WAPI-CERT' },
  osen: { id: 'device.telemetry.wifiSecurity.osen', defaultMessage: 'OSEN' },
  passpoint: { id: 'device.telemetry.wifiSecurity.passpoint', defaultMessage: 'Passpoint' },
});

function formatToken(
  token: string | undefined,
  messages: Record<string, MessageDescriptor>,
  intl: IntlShape,
): string | undefined {
  if (!token) return undefined;
  const desc = Object.prototype.hasOwnProperty.call(messages, token) ? messages[token] : undefined;
  return desc ? intl.formatMessage(desc) : token;
}

export const macRandomizationLabel = (token: string | undefined, intl: IntlShape) =>
  formatToken(token, MAC_RANDOMIZATION_MESSAGES, intl);

export const wifiStandardLabel = (token: string | undefined, intl: IntlShape) =>
  formatToken(token, WIFI_STANDARD_MESSAGES, intl);

export const wifiSecurityLabel = (token: string | undefined, intl: IntlShape) =>
  formatToken(token, WIFI_SECURITY_MESSAGES, intl);
