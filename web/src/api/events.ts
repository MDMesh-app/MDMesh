import { apiClient } from './client';

export interface DeviceEvent {
  id: number;
  type: string;
  ts: number;
  detail?: string | null;
}

/** The newest events the server returns when no limit is asked for (AgentAdminResource.listEvents). */
export const EVENTS_LIMIT = 200;

export async function getEvents(deviceId: number | string, since = 0): Promise<DeviceEvent[]> {
  return apiClient.get<DeviceEvent[]>(`/private/agent/v1/devices/${deviceId}/events?since=${since}`);
}
