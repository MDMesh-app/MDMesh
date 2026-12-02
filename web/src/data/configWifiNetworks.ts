// A configuration's Wi-Fi networks (Configuration.wifiNetworks): saved on every device of the configuration whose
// agent advertises device.configWifiNetworks (agent 0.7.0), sent in config.apply's wifiNetworks section.
// The rules are the server's and the agent's (DesiredWifiNetwork, WifiNetworkWriter.problem).

export type ConfigWifiSecurity = 'open' | 'wep' | 'wpa' | 'wpa3';

export interface ConfigWifiNetwork {
  ssid: string;
  security: ConfigWifiSecurity;
  /** Kept by the server and shown in the editor; none for an open network. */
  password?: string;
  hidden: boolean;
}

export type ConfigWifiProblem = 'ssid' | 'duplicate' | 'openPassword' | 'wepKey' | 'wpaPassword' | 'wpa3Password';

export const WIFI_NETWORKS_AGENT = '0.7.0';
export const MAX_WIFI_NETWORKS = 50;

const SECURITY: ReadonlySet<string> = new Set(['open', 'wep', 'wpa', 'wpa3']);
const PASSPHRASE = /^[ -~]{8,63}$/;
const HEX_KEY = /^[0-9A-Fa-f]{64}$/;
/** A 64- or 128-bit WEP key: 5 or 13 characters, or 10 or 26 hex digits. */
const WEP_KEY = /^(?:[ -~]{5}|[ -~]{13}|[0-9A-Fa-f]{10}|[0-9A-Fa-f]{26})$/;

/** The networks of a loaded configuration; anything else (a list row, an older server) reads as none. */
export function readWifiNetworks(value: unknown): ConfigWifiNetwork[] {
  if (!Array.isArray(value)) return [];
  return value
    .filter((n): n is Record<string, unknown> => !!n && typeof n === 'object')
    .map((n) => ({
      ssid: typeof n.ssid === 'string' ? n.ssid : '',
      security: (SECURITY.has(String(n.security)) ? n.security : 'wpa') as ConfigWifiSecurity,
      password: typeof n.password === 'string' ? n.password : undefined,
      hidden: n.hidden === true,
    }));
}

/** What is wrong with network [index] of [all], or null. */
export function wifiNetworkProblem(all: ConfigWifiNetwork[], index: number): ConfigWifiProblem | null {
  const n = all[index];
  const bytes = new TextEncoder().encode(n.ssid).length;
  if (bytes < 1 || bytes > 32) return 'ssid';
  if (all.findIndex((o) => o.ssid === n.ssid) !== index) return 'duplicate';
  const password = n.password ?? '';
  if (n.security === 'open') return password === '' ? null : 'openPassword';
  if (n.security === 'wep') return WEP_KEY.test(password) ? null : 'wepKey';
  if (PASSPHRASE.test(password) || (n.security === 'wpa' && HEX_KEY.test(password))) return null;
  return n.security === 'wpa' ? 'wpaPassword' : 'wpa3Password';
}

/** True when any network would be refused by the server. */
export function hasWifiNetworkProblem(all: ConfigWifiNetwork[]): boolean {
  return all.some((_, i) => wifiNetworkProblem(all, i) !== null);
}

/** For change detection: the same networks in the same order are no change. */
export function wifiNetworksSignature(value: unknown): string {
  return JSON.stringify(readWifiNetworks(value).map((n) => [n.ssid, n.security, n.password ?? '', n.hidden]));
}
