export interface ParsedSemver {
  core: number[];
  prerelease: string[] | null;
}

/**
 * Matches dotted numeric releases (optional leading `v`), optional `-pre.release`, and optional `+build`.
 * Rejects empty or non-numeric core/pre-release segments so `""` is never coerced to `0`.
 */
const SEMVER_RE = /^[vV]?(\d+(?:\.\d+)*)(?:-([^+.\s]+(?:\.[^+.\s]+)*))?(?:\+[^\s]+)?$/;
const DIGITS_RE = /^\d+$/;

/** Parse a semver-like version string (e.g. "0.7.0", "v0.7.0-rc.1+42"), or return null when unreadable. */
export function parseSemver(raw: string | null | undefined): ParsedSemver | null {
  if (typeof raw !== 'string') return null;
  const trimmed = raw.trim();
  if (!trimmed) return null;
  const match = SEMVER_RE.exec(trimmed);
  if (!match) return null;
  const core = match[1].split('.').map((part) => Number(part));
  if (core.some((n) => !Number.isSafeInteger(n) || n < 0)) return null;
  const prerelease = match[2] ? match[2].split('.') : null;
  return { core, prerelease };
}

/**
 * SemVer 2.0.0 comparison of two parsed versions:
 * - numeric core segments (missing trailing segments default to 0: `0.6.5 < 0.6.10`, `0.9.0 < 0.10.0`),
 * - pre-release sorts below its final release (`0.7.0-rc.1 < 0.7.0`),
 * - pre-release identifiers compare numerically when both are digits, numeric < lexical, otherwise lexically,
 *   with fewer identifiers sorting before more.
 * Returns null if either version is not parseable as semver.
 */
export function compareSemver(a: string | null | undefined, b: string | null | undefined): number | null {
  const pa = parseSemver(a);
  const pb = parseSemver(b);
  if (!pa || !pb) return null;

  const maxCore = Math.max(pa.core.length, pb.core.length);
  for (let i = 0; i < maxCore; i++) {
    const d = (pa.core[i] ?? 0) - (pb.core[i] ?? 0);
    if (d !== 0) return d < 0 ? -1 : 1;
  }

  if (!pa.prerelease && !pb.prerelease) return 0;
  if (pa.prerelease && !pb.prerelease) return -1;
  if (!pa.prerelease && pb.prerelease) return 1;

  const preA = pa.prerelease!;
  const preB = pb.prerelease!;
  const minPre = Math.min(preA.length, preB.length);
  for (let i = 0; i < minPre; i++) {
    const idA = preA[i];
    const idB = preB[i];
    if (idA === idB) continue;
    const numA = DIGITS_RE.test(idA);
    const numB = DIGITS_RE.test(idB);
    if (numA && numB) {
      const nA = Number(idA);
      const nB = Number(idB);
      if (nA !== nB) return nA < nB ? -1 : 1;
    } else if (numA !== numB) {
      return numA ? -1 : 1;
    } else {
      return idA < idB ? -1 : 1;
    }
  }
  if (preA.length !== preB.length) return preA.length < preB.length ? -1 : 1;
  return 0;
}

/** True when `reported` is a parseable version strictly older than `latest`. */
export function isOutdatedAgentVersion(
  reported: string | null | undefined,
  latest: string | null | undefined,
): boolean {
  const cmp = compareSemver(reported, latest);
  return cmp !== null && cmp < 0;
}

/**
 * Total order comparator for non-empty agent version strings: semver order when both parse,
 * valid semver above non-semver text, and natural text order as fallback.
 */
export function compareAgentVersions(a: string, b: string): number {
  const cmp = compareSemver(a, b);
  if (cmp !== null) return cmp;
  const pa = parseSemver(a);
  const pb = parseSemver(b);
  if (pa && !pb) return 1;
  if (!pa && pb) return -1;
  return a.localeCompare(b, undefined, { numeric: true, sensitivity: 'base' });
}
