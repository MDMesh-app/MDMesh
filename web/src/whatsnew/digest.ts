// A run of releases (bundle.ts loadGap) as What's new counts and groups them: a count per section across the run,
// the run's items by section, and each release's upgrade steps. Built on releaseEntry (data/releaseNotes.ts), so the
// sections, headline and intro are the ones Settings' Updates card reads. Any read notes give a digest: nothing
// here throws on odd notes.
import { releaseEntry, type ReleaseEntry } from '../data/releaseNotes';
import { FRAGMENT_TYPES, isSecurityGroup, sectionSize, type NotesSection, type ParsedSection } from './changelog';

/** What What's new groups by: a CHANGELOG section, Security by its label, everything else Under the hood. */
export type DigestKey = 'new' | 'headsUp' | 'fixes' | 'security' | 'underTheHood';

/** One release's sections of a kind ("New" and "New (agent 0.3.4)" are both New). */
export interface VersionGroup {
  /** null for Unreleased. */
  version: string | null;
  sections: NotesSection[];
}

export interface DigestGroup {
  key: DigestKey;
  /** As CHANGELOG.md labels it: "New", "Heads-up", "Fixes", "Security", "Under the hood". */
  title: string;
  /** Its top-level items across the run (sectionSize). */
  size: number;
  /** Newest release first; a release with none of it is left out. */
  versions: VersionGroup[];
}

export interface Digest {
  /** The run's releases, newest first. */
  entries: ReleaseEntry[];
  /** The groups the run has, in this order: New, Heads-up, Fixes, Security, Under the hood. */
  groups: DigestGroup[];
  /** Each release's Upgrading sections, newest first; never counted, never a group. */
  upgrading: VersionGroup[];
  /** The counted items (New, Heads-up, Fixes, Security) are few enough to read as one scroll. */
  flat: boolean;
}

/** The groups counted (the tiles), in order. Under the hood is listed, not counted. */
export const COUNTED: readonly DigestKey[] = ['new', 'headsUp', 'fixes', 'security'];
/** Up to this many counted items, a run reads flat: a patch release stays one scroll. */
export const FLAT_UP_TO = 12;

/** Each group's title, as CHANGELOG.md labels the sections; the tiles use it too. */
export const TITLE: Readonly<Record<DigestKey, string>> = {
  new: FRAGMENT_TYPES.new,
  headsUp: FRAGMENT_TYPES['heads-up'],
  fixes: FRAGMENT_TYPES.fixes,
  security: FRAGMENT_TYPES.security,
  underTheHood: FRAGMENT_TYPES['under-the-hood'],
};

/** Which group a section counts in: Security by its label (isSecurityGroup), the rest by kind. */
export function sectionKey(s: NotesSection): DigestKey | 'upgrading' {
  if (isSecurityGroup(s)) return 'security';
  if (s.kind === 'new' || s.kind === 'headsUp' || s.kind === 'fixes' || s.kind === 'upgrading') return s.kind;
  return 'underTheHood';
}

/** The run's sections (newest first, as loadGap gives them) as a digest. */
export function digest(sections: readonly ParsedSection[]): Digest {
  const entries = sections.map((s) => releaseEntry(s.version, s.date, s.notes));
  const byKey = new Map<DigestKey | 'upgrading', VersionGroup[]>();
  for (const e of entries) {
    const own = new Map<DigestKey | 'upgrading', NotesSection[]>();
    for (const s of e.groups) own.set(sectionKey(s), [...(own.get(sectionKey(s)) ?? []), s]);
    for (const [k, list] of own) byKey.set(k, [...(byKey.get(k) ?? []), { version: e.version, sections: list }]);
  }
  const groups = (Object.keys(TITLE) as DigestKey[]).flatMap((key) => {
    const versions = byKey.get(key);
    if (!versions) return [];
    const size = versions.reduce((n, v) => n + v.sections.reduce((m, s) => m + sectionSize(s), 0), 0);
    return [{ key, title: TITLE[key], size, versions }];
  });
  const counted = groups.reduce((n, g) => n + (COUNTED.includes(g.key) ? g.size : 0), 0);
  return { entries, groups, upgrading: byKey.get('upgrading') ?? [], flat: counted <= FLAT_UP_TO };
}
