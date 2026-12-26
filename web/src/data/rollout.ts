// Rules for the staged agent rollout, shared by the Overview and Settings.
import type { ActiveRollout } from '../api/rollout';
import type { UpdateStatus } from '../api/updates';
import { rolloutAheadOfServer } from './updateStatus';

/** A rollout that is still running (canary or fleet stage); done and cancelled ones are history. */
export const rolloutActive = (r: ActiveRollout | null | undefined): r is ActiveRollout =>
  !!r && (r.stage === 'canary' || r.stage === 'fleet');

/** A running rollout that has stalled because its agent is newer than the server: the server's version, else null. */
export const rolloutStalledOn = (r: ActiveRollout | null | undefined, s: UpdateStatus | null | undefined): string | null =>
  rolloutActive(r) ? rolloutAheadOfServer(r.targetVersion, s) : null;
