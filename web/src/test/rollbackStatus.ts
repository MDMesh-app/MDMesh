// A Roll back as the supervisor records it, shared with supervisor/test.js (which checks its real records against the
// JSON), so the console's tests can't drift from what the supervisor sends.
import type { ApplyState } from '../api/updates';
import records from './rollbackStatus.json';

/** The Roll back `state` from rollbackStatus.json, ended `finishedAgo` ms ago (the console's notices are timed). */
export function rollbackStatus(
  state: 'running' | 'worked' | 'failed',
  finishedAgo = 60_000,
): { current: string; apply: ApplyState } {
  const { current, apply } = records[state];
  const now = Date.now();
  return {
    current,
    apply: {
      ...(apply as ApplyState),
      startedAt: now - finishedAgo - 60_000,
      finishedAt: apply.finishedAt === null ? null : now - finishedAgo,
    },
  };
}
