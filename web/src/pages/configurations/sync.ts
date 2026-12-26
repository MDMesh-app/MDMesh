import type { ConfigSyncSummary } from '../../api/configSync';
import type { BarSegment } from '../../ui';

export type SyncTone = 'ok' | 'warn' | 'alert' | 'idle';

export interface SyncLine {
  segments: BarSegment[];
  text: string;
  tone: SyncTone;
}

const plural = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;

/** How many wiped devices a configuration has when they are all it has, else 0. */
export function wipedOnly(s: ConfigSyncSummary | undefined): number {
  return s && s.total === 0 ? (s.wiped ?? 0) : 0;
}

/** "Used only by 2 wiped devices", or null when that isn't the case. */
export function wipedOnlyLine(s: ConfigSyncSummary | undefined): string | null {
  const n = wipedOnly(s);
  return n > 0 ? `Used only by ${plural(n, 'wiped device')}` : null;
}

/** Every device the server counts when it refuses a delete, wiped ones too (undefined = unknown). */
export function devicesBlockingDelete(s: ConfigSyncSummary | undefined): number | undefined {
  return s ? s.total + (s.wiped ?? 0) : undefined;
}

/**
 * The sync bar and line under a configuration card. The summary's four counts are disjoint
 * (in sync + out of sync + agent too old + never reported = total), wiped devices aside. Out of sync is not "applying":
 * it counts devices whose apply failed, and ones that applied all their agent can (the device page says which).
 */
export function syncLine(s: ConfigSyncSummary | undefined, unavailable: boolean): SyncLine {
  if (!s || s.total === 0) {
    return {
      segments: [],
      text: wipedOnlyLine(s) ?? (unavailable && !s ? 'Sync status unavailable' : 'Not used by any device yet'),
      tone: 'idle',
    };
  }
  const failed = Math.min(s.failed ?? 0, s.outOfSync);
  const otherOutOfSync = s.outOfSync - failed;
  const segments: BarSegment[] = [
    { value: s.inSync, tone: 'ok' },
    ...(failed > 0 ? [{ value: failed, tone: 'alert' as const }] : []),
    { value: otherOutOfSync + s.unsupported, tone: 'warn' },
    { value: s.neverSeen, tone: 'idle' },
  ];
  if (s.inSync === s.total) {
    return { segments, text: s.total === 1 ? 'In sync' : `All ${s.total} in sync`, tone: 'ok' };
  }
  const parts = [
    `${s.inSync} of ${s.total} in sync`,
    failed > 0 ? `${failed} apply failed` : null,
    otherOutOfSync > 0 ? `${otherOutOfSync} out of sync` : null,
    s.unsupported > 0 ? `${plural(s.unsupported, 'agent')} too old` : null,
    s.neverSeen > 0 ? `${s.neverSeen} not reported yet` : null,
  ].filter(Boolean);
  const tone: SyncTone = failed > 0 ? 'alert' : otherOutOfSync + s.unsupported > 0 ? 'warn' : 'idle';
  return { segments, text: parts.join(' · '), tone };
}

/** "Used by 2 devices, both in sync." (editor subtitle). */
export function usedByLine(s: ConfigSyncSummary | undefined): { count: number; rest: string } | null {
  if (!s || s.total === 0) return null;
  const n = s.total;
  let rest: string;
  if (s.inSync === n) rest = n === 1 ? ', in sync.' : n === 2 ? ', both in sync.' : ', all in sync.';
  else if (s.inSync === 0) rest = ', none in sync yet.';
  else rest = `, ${s.inSync} in sync.`;
  return { count: n, rest };
}

export { plural };
