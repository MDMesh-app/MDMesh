// Staged agent-APK rollout (canary → fleet). Talks to /private/agent/v1/rollout on the Java server
// (session-cookie auth via apiClient). Progress counts are derived server-side from each device's
// reported agentVersion + the app.silentInstall capability gate.
import { apiClient } from './client';

export interface RolloutCounts {
  total: number;
  updated: number;
  pending: number;
  outstanding: number;
  ineligible: number;
}

export interface RolloutProgress {
  stage: string;
  targetVersion: string;
  canary: RolloutCounts;
  fleet: RolloutCounts | null; // null until the rollout is promoted to fleet
  /** Devices outside the canary that the user can see; 0 means a promote would reach nobody. */
  others?: number;
}

export interface ActiveRollout {
  id: number;
  targetVersion: string;
  packageName: string;
  apkVersionCode: number | null;
  stage: 'canary' | 'fleet' | 'done' | 'cancelled';
  createdAt: number;
  updatedAt: number;
  progress: RolloutProgress;
}

/** Current-device progress against a mirrored agent target, including after a rollout finishes. */
export interface RolloutTargetSummary {
  targetVersion: string;
  progress: RolloutCounts;
  /** Every update-capable enrolled device is current; an empty fleet is not complete. */
  complete: boolean;
}

export interface CreateRolloutRequest {
  targetVersion: string;
  packageName: string;
  apkVersionCode: number;
  apkSha256: string;
  canaryDeviceNumbers: string[];
  // apkUrl is built server-side from the deployment's base URL — not sent by the client.
}

const BASE = '/private/agent/v1/rollout';
const scope = (customerId?: number) => customerId === undefined ? '' : `?customerId=${customerId}`;

export type RolloutCandidate = { number: string; description?: string | null; lastUpdate?: number };

export function getRolloutCandidates(customerId: number, query: string) {
  return apiClient.get<{ items: RolloutCandidate[]; totalItemsCount: number }>(
    `${BASE}/devices${scope(customerId)}&q=${encodeURIComponent(query)}`,
  );
}

/** The current canary/fleet rollout for this customer, or null if none is active. */
export async function getActiveRollout(customerId?: number): Promise<ActiveRollout | null> {
  return apiClient.get<ActiveRollout | null>(`${BASE}/active${scope(customerId)}`);
}

export async function getRolloutTargetSummary(targetVersion: string, customerId?: number): Promise<RolloutTargetSummary> {
  const customer = customerId === undefined ? '' : `&customerId=${customerId}`;
  return apiClient.get<RolloutTargetSummary>(`${BASE}/summary?targetVersion=${encodeURIComponent(targetVersion)}${customer}`);
}

/** Start a canary-stage rollout. Throws ApiError (e.g. a rollout is already active). */
export async function createRollout(req: CreateRolloutRequest, customerId?: number): Promise<ActiveRollout> {
  return apiClient.post<ActiveRollout>(`${BASE}${scope(customerId)}`, req);
}

/** Advance a canary rollout to the rest of the fleet. */
export async function promoteRollout(id: number, customerId?: number): Promise<ActiveRollout> {
  return apiClient.post<ActiveRollout>(`${BASE}/${id}/promote${scope(customerId)}`);
}

/** Stop offering the update (in-flight installs run their course). */
export async function cancelRollout(id: number, customerId?: number): Promise<void> {
  await apiClient.post<void>(`${BASE}/${id}/cancel${scope(customerId)}`);
}
