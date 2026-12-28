import { apiClient } from './client';

export interface SecurityTelemetry {
  isDeviceOwner?: boolean;
  storageEncrypted?: boolean;
  deviceSecure?: boolean;
  adbEnabled?: boolean;
  devOptionsEnabled?: boolean;
  unknownSourcesAllowed?: boolean;
  patchAgeDays?: number | null;
  pendingSystemUpdateAt?: number | null;
  pendingSystemUpdateSecurityPatch?: boolean | null;
  [key: string]: unknown;
}

export interface TelemetrySnapshot {
  dynamic?: Record<string, unknown>;
  hardware?: Record<string, unknown>;
  identity?: Record<string, unknown>;
  security?: SecurityTelemetry;
}

export async function getTelemetry(deviceId: number | string): Promise<TelemetrySnapshot | null> {
  return apiClient.get<TelemetrySnapshot | null>(`/private/agent/v1/devices/${deviceId}/telemetry`);
}
