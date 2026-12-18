// The release feed's notes read as entries (releaseNotes.ts), with the Markdown reader. The console imports this
// on demand (Settings → Updates), so the reader is only downloaded when an update with notes is on offer.
import { parseNotes } from '../whatsnew/markdown';
import { releaseEntry, releaseTexts, type ReleaseEntry } from './releaseNotes';

/** The notes as entries, newest first (releaseTexts). */
export function parseReleaseEntries(
  raw: string | null | undefined,
  version: string | null | undefined,
  publishedAt?: string | null,
): ReleaseEntry[] {
  return releaseTexts(raw, version, publishedAt).map((t) => releaseEntry(t.version, t.date, parseNotes(t.body)));
}
