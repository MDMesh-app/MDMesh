// Which CHANGELOG.md section this console's What's new shows, from the notes bundled at build time
// (vite.changelog.ts, changelogNotes).
//
// The version is the one the server reports (`/update/status` `current`, which Settings and the sign-in page show):
// the supervisor knows it on every kind of install, while a console build knows its own only in release images
// (VITE_APP_VERSION). The build's version is the fallback when the supervisor can't be reached. A version this build
// has no section for shows nothing. In a dev build (`vite`) with fragments in changes/, it is Unreleased.
import { hasUnreleased, load, versions } from 'virtual:mdmesh-changelog';
import { compareVersions } from '../data/releaseNotes';
import { RELEASE_VERSION, type ChangelogSection } from './changelog';
import { sinceVersion } from './seen';

/** The notes a console shows: `id` keys "seen" (seen.ts); `version` is null for Unreleased. */
export interface WhatsNewTarget {
  id: string;
  version: string | null;
}

export const UNRELEASED: WhatsNewTarget = { id: 'unreleased', version: null };

const release = (v: string | null | undefined): string | null => {
  const s = v?.trim().replace(/^v/, '');
  return s && RELEASE_VERSION.test(s) ? s : null;
};

/** The build's own version (release images only). */
export const BUILD_VERSION = release(import.meta.env.VITE_APP_VERSION);

/** The first of `candidates` (the server's version, then the build's) whose section this build carries. */
export function whatsNewTarget(candidates: ReadonlyArray<string | null | undefined>): WhatsNewTarget | null {
  if (hasUnreleased) return UNRELEASED;
  for (const c of candidates) {
    const v = release(c);
    if (v && versions.includes(v)) return { id: v, version: v };
  }
  return null;
}

/** The section's text (its chunk loads on first use); null if it isn't there or the chunk can't load. */
export async function loadSection(target: WhatsNewTarget): Promise<ChangelogSection | null> {
  try {
    const notes = await load();
    return target.version === null ? notes.unreleased : (notes.sections[target.version] ?? null);
  } catch {
    return null;
  }
}

/** What What's new shows for a target: every release since the one this browser saw before it. */
export interface ReleaseGap {
  /** The version this browser saw before (seen.ts sinceVersion); null when the gap is the target alone. */
  since: string | null;
  /** The sections of the gap's releases this console carries, newest first: the target's always, first. */
  sections: ChangelogSection[];
  /** Releases known to be in the gap whose notes this console doesn't carry (a patch released from maint/*). */
  missing: string[];
}

/**
 * The releases after `since` up to the target, in version order (release.yml tags in that order). `known` are
 * versions the console knows were released (the server's, the one the last update came from), whose notes it may
 * not carry: each in the gap is listed as missing rather than left out. Null when the target's notes can't load.
 */
export async function loadGap(target: WhatsNewTarget, known: ReadonlyArray<string | null | undefined>): Promise<ReleaseGap | null> {
  const own = await loadSection(target);
  const current = target.version;
  if (!own || current === null) return own && { since: null, sections: [own], missing: [] };
  const since = sinceVersion(current);
  const newest = (a: string, b: string) => compareVersions(b, a);
  // After `since`; with none, the target alone, or a version newer than it (a server ahead of this console's notes).
  const after = (v: string) => (since ? compareVersions(v, since) > 0 : compareVersions(v, current) >= 0);
  const sections = [own];
  for (const v of versions.filter((v) => after(v) && compareVersions(v, current) < 0).sort(newest)) {
    const s = await loadSection({ id: v, version: v });
    if (s) sections.push(s);
  }
  const missing = [...new Set(known.map(release))].filter((v): v is string => !!v && !versions.includes(v) && after(v));
  return { since, sections, missing: missing.sort(newest) };
}

/** The GitHub release of a version; for Unreleased, the fragments on main. */
export function releaseNotesUrl(target: WhatsNewTarget): string {
  return target.version === null
    ? 'https://github.com/MDMesh-app/MDMesh/tree/main/changes'
    : `https://github.com/MDMesh-app/MDMesh/releases/tag/v${target.version}`;
}
