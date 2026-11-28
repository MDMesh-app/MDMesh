// Builds the Android QR provisioning payload for the MDMesh agent. Crucially it carries the
// SERVER_URL extra, so one prebuilt APK works for any deployment (the agent reads it at enrollment).
//
// Deploy-specific values default to the shipped debug build and can be overridden at web-build time:
//   VITE_AGENT_PACKAGE     applicationId of the distributed APK (default com.mdmesh.agent.debug)
//   VITE_AGENT_CHECKSUM    PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM of the signing cert
//   VITE_AGENT_APK_URL     where the APK is hosted (default <origin>/files/agent.apk)

import { wifiProblem } from './checks';

const env = import.meta.env as Record<string, string | undefined>;

const AGENT_PACKAGE = env.VITE_AGENT_PACKAGE || 'com.mdmesh.agent.debug';
const ADMIN_COMPONENT = `${AGENT_PACKAGE}/com.mdmesh.agent.admin.AdminReceiver`;
const SIGNATURE_CHECKSUM = env.VITE_AGENT_CHECKSUM || 'YMEWhg_-ydciRFgtdOZbQ-W_aPPz7orHKuqfn13Ujaw';

/** Server origin — same-origin in production (Caddy serves the SPA and proxies the API). */
export function serverBaseUrl(): string {
  return window.location.origin;
}

export function agentApkUrl(): string {
  // VITE_AGENT_APK_URL may be absolute (https://…) or origin-relative (/update/agent.apk → resolved
  // against this deployment's origin). Release builds set it to the supervisor's verified APK mirror.
  const u = env.VITE_AGENT_APK_URL;
  if (u) return u.startsWith('/') ? `${serverBaseUrl()}${u}` : u;
  return `${serverBaseUrl()}/files/agent.apk`;
}

export type WifiSecurity = 'WPA' | 'WEP' | 'NONE' | 'EAP';
/** Optional Wi-Fi to bake into the QR so the device joins it DURING provisioning (before it downloads
 *  the agent). The password is embedded in the QR in plaintext — that's inherent to Android QR Wi-Fi. */
export interface WifiConfig {
  ssid: string;
  password?: string;
  security?: WifiSecurity;
}

/** The provisioning JSON a fresh device scans (6-tap → QR scanner). Pass `wifi` to pre-connect it. */
export function buildProvisioningPayload(token: string, wifi?: WifiConfig): string {
  const payload: Record<string, unknown> = {
    'android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME': ADMIN_COMPONENT,
    'android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM': SIGNATURE_CHECKSUM,
    'android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION': agentApkUrl(),
    'android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE': {
      'com.mdmesh.ENROLL_TOKEN': token,
      'com.mdmesh.SERVER_URL': serverBaseUrl(),
    },
    'android.app.extra.PROVISIONING_SKIP_ENCRYPTION': true,
    'android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED': true,
  };
  const ssid = wifi?.ssid?.trim();
  // A network the device can't join (no password, EAP) would stop setup at the Wi-Fi step: left out instead, the
  // device asks for Wi-Fi on its screen. The Enroll page says why (enroll/checks.ts).
  if (ssid && !wifiProblem(wifi)) {
    const security: WifiSecurity = wifi?.security ?? (wifi?.password ? 'WPA' : 'NONE');
    payload['android.app.extra.PROVISIONING_WIFI_SSID'] = ssid;
    payload['android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE'] = security;
    if (security !== 'NONE' && wifi?.password) {
      payload['android.app.extra.PROVISIONING_WIFI_PASSWORD'] = wifi.password;
    }
  }
  return JSON.stringify(payload);
}

/** Where `adb push` puts enroll.json: the agent's own external files directory (agent FileProvisioning reads it). */
export const ENROLL_JSON_DEVICE_PATH = `/sdcard/Android/data/${AGENT_PACKAGE}/files/enroll.json`;

/**
 * The enroll.json for enrollment over adb (no QR, no NFC: issue #196): the token and this server, as the QR's admin
 * extras carry them, and the same Wi-Fi keys as the QR, which the agent joins before it enrolls. A Wi-Fi the device
 * can't join is left out, as from the QR.
 */
export function buildEnrollJson(token: string, wifi?: WifiConfig): string {
  const json: Record<string, unknown> = {
    'com.mdmesh.SERVER_URL': serverBaseUrl(),
    'com.mdmesh.ENROLL_TOKEN': token,
  };
  const ssid = wifi?.ssid?.trim();
  if (ssid && !wifiProblem(wifi)) {
    const security: WifiSecurity = wifi?.security ?? (wifi?.password ? 'WPA' : 'NONE');
    json['android.app.extra.PROVISIONING_WIFI_SSID'] = ssid;
    json['android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE'] = security;
    if (security !== 'NONE' && wifi?.password) json['android.app.extra.PROVISIONING_WIFI_PASSWORD'] = wifi.password;
  }
  return `${JSON.stringify(json, null, 2)}\n`;
}

/** The adb commands that enroll a device with enroll.json (the agent app installed from `apk`). */
export function adbEnrollCommands(apk = 'mdmesh-agent.apk'): string {
  return [
    `adb install ${apk}`,
    `adb shell dpm set-device-owner ${ADMIN_COMPONENT}`,
    `adb push enroll.json ${ENROLL_JSON_DEVICE_PATH}`,
    `adb shell am start -n ${AGENT_PACKAGE}/com.mdmesh.agent.MainActivity`,
  ].join('\n');
}
