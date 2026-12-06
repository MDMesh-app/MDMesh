import { apiClient } from './client';

export async function getCustomerEnrollmentConfiguration(): Promise<number | null> {
  const settings = await apiClient.get<{ newDeviceConfigurationId?: number }>('/private/settings');
  return settings?.newDeviceConfigurationId ?? null;
}

// Mint an enrollment token (see server agent v1 contract):
//   POST /rest/private/agent/v1/token  ->  { token, ... }
// The token is embedded into the device's QR provisioning bundle. The exact
// shape is not strongly typed server-side here, so we read defensively.

export interface EnrollTokenResponse {
  token?: string;
  expiresAt?: number;
  /** When the server made it (server clock, ms). */
  createdAt?: number;
  /** How many devices the token enrolls; absent from a server that predates it, whose tokens are single-use. */
  maxUses?: number;
  [key: string]: unknown;
}

/** How many devices a token enrolls and for how long it is valid; omitted: one device, for 24 hours. */
export interface EnrollTokenLimits {
  maxUses?: number;
  validHours?: number;
}

export async function mintEnrollToken(
  configurationId?: number,
  limits: EnrollTokenLimits = {},
): Promise<EnrollTokenResponse> {
  // configurationId binds the enrolled device to that configuration (server validates ownership);
  // omitted -> the server's settings default applies.
  return apiClient.post<EnrollTokenResponse>('/private/agent/v1/token', {
    ...(configurationId ? { configurationId } : {}),
    ...(limits.maxUses ? { maxUses: limits.maxUses } : {}),
    ...(limits.validHours ? { validHours: limits.validHours } : {}),
  });
}

/**
 * Stop every enrollment code of this account that still works, those for a batch already printed or shared
 * included: POST /rest/private/agent/v1/token/revoke-all -> { revoked }. Devices already enrolled are not affected.
 * A server that predates it answers 404.
 */
export async function revokeAllEnrollTokens(customerId?: number): Promise<{ revoked?: number }> {
  const query = customerId == null ? '' : `?customerId=${customerId}`;
  return (await apiClient.post<{ revoked?: number } | undefined>(`/private/agent/v1/token/revoke-all${query}`, {})) ?? {};
}

/** A device that enrolled since a code was made: GET /rest/private/agent/v1/devices/enrolled (server 0.5+). */
export interface EnrolledDevice {
  number: string;
  description?: string;
  /** Server time, ms. */
  enrollTime: number;
  /** Server time, ms: equal to enrollTime until the device's first check-in. */
  lastUpdate?: number;
}

/** The answer of GET /private/agent/v1/devices/enrolled: the devices, and the server's clock when it answered. */
export interface EnrolledSince {
  devices: EnrolledDevice[];
  /** Server time, ms: what the devices' times are compared with (never the browser's clock). */
  serverTime: number;
}

/**
 * The devices (this user may see) enrolled at or after `since` (server time), newest first, at most `limit`. A server
 * that predates it answers 404.
 */
export async function listEnrolledSince(since: number, limit = 25, signal?: AbortSignal, customerId?: number): Promise<EnrolledSince> {
  const customer = customerId == null ? '' : `&customerId=${customerId}`;
  const res = await apiClient.get<Partial<EnrolledSince> | null>(
    `/private/agent/v1/devices/enrolled?since=${encodeURIComponent(String(since))}&limit=${limit}${customer}`,
    signal,
  );
  return {
    devices: Array.isArray(res?.devices) ? res.devices : [],
    serverTime: typeof res?.serverTime === 'number' ? res.serverTime : Date.now(),
  };
}
