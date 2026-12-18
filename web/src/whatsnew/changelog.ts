// CHANGELOG.md as the What's new dialog reads it. A release's section is cut out by the rules of
// release/changelog-section.sh, which writes the release's tag annotation and GitHub release notes, so the dialog says
// exactly what the release notes say. markdown.ts reads the section's text into the blocks of plain data defined here,
// which the dialog renders as React elements, never as HTML.
//
// No DOM and no Markdown reader here: the console imports this at runtime, and vite.changelog.ts at build time.

/** A release version as the release script takes it: X.Y.Z. */
export const RELEASE_VERSION = /^\d+\.\d+\.\d+$/;

/**
 * changelog-section.sh's `norm`: CRs and trailing spaces and tabs off, runs of blank lines squeezed to one, leading
 * and trailing blank lines dropped.
 */
export function normalize(text: string): string {
  const out: string[] = [];
  let blank = false;
  for (const raw of text.split('\n')) {
    const line = raw.replace(/\r$/, '').replace(/[ \t]+$/, '');
    if (line === '') {
      blank = true;
      continue;
    }
    if (out.length && blank) out.push('');
    out.push(line);
    blank = false;
  }
  return out.join('\n');
}

export interface ChangelogSection {
  /** "0.3.7", or null for Unreleased. */
  version: string | null;
  /** The heading's date ("## v0.3.7 — 2026-10-22"), if it has one. */
  date: string | null;
  /** The section's text, normalized. */
  body: string;
}

const escape = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** The lines of the section under the one heading `heading` matches, and that heading; null unless exactly one does. */
function cut(changelog: string, heading: RegExp): { head: string; body: string } | null {
  const lines = changelog.split('\n').map((l) => l.replace(/\r$/, ''));
  const at = lines.flatMap((l, i) => (heading.test(l) ? [i] : []));
  if (at.length !== 1) return null;
  const start = at[0] + 1;
  let end = lines.findIndex((l, i) => i >= start && l.startsWith('## '));
  if (end === -1) end = lines.length;
  return { head: lines[at[0]], body: normalize(lines.slice(start, end).join('\n')) };
}

const dateOf = (head: string) => /\b(\d{4}-\d{2}-\d{2})\b/.exec(head)?.[1] ?? null;

/**
 * The section `## vX.Y.Z …` of CHANGELOG.md, as release/changelog-section.sh cuts it: from the line after its heading
 * (`## v0.3.7` followed by a space or the line's end) to the next `## ` line. Null wherever the script refuses to tag:
 * no such heading, more than one, an empty section, or one with an HTML comment (a leftover `<!-- pending -->`).
 */
export function releaseSection(changelog: string, version: string): ChangelogSection | null {
  const v = version.replace(/^v/, '');
  if (!RELEASE_VERSION.test(v)) return null;
  const found = cut(changelog, new RegExp(`^## v${escape(v)}(\\s|$)`));
  if (!found || !found.body || found.body.includes('<!--')) return null;
  return { version: v, date: dateOf(found.head), body: found.body };
}

/** The fragment types of changes/ (pyproject.toml's [tool.towncrier]), in their order, with their headings. */
export const FRAGMENT_TYPES: Readonly<Record<string, string>> = {
  upgrading: 'Upgrading',
  'heads-up': 'Heads-up',
  security: 'Security',
  new: 'New',
  fixes: 'Fixes',
  'under-the-hood': 'Under the hood',
};

/**
 * The fragments in changes/ (file name and text) as the section towncrier would render from them
 * (release/changelog-template.md): a heading per type, a "- " bullet per fragment, continuation lines indented by 2.
 * Within a type, names of only digits (PR numbers) come last, by number, as towncrier sorts them; fragments of one name
 * (`380.fixes.md`, `380.fixes.1.md`) by their counter here, in directory order in towncrier. A name that isn't
 * `<name>.<type>[.<n>].md` is skipped (t0-fast's changelog job refuses it). Null when there are none.
 */
export function unreleasedSection(fragments: readonly { name: string; text: string }[]): ChangelogSection | null {
  type Entry = { name: string; counter: number; text: string };
  const byType = new Map<string, Entry[]>();
  for (const f of fragments) {
    const m = /^(.+)\.([a-z-]+)(?:\.(\d+))?\.md$/.exec(f.name);
    if (!m || !(m[2] in FRAGMENT_TYPES) || !f.text.trim()) continue;
    byType.set(m[2], [...(byType.get(m[2]) ?? []), { name: m[1], counter: Number(m[3] ?? 0), text: f.text }]);
  }
  const digits = (n: string) => Number(/^\d+$/.test(n));
  const order = (a: Entry, b: Entry) =>
    digits(a.name) - digits(b.name) || a.name.localeCompare(b.name, 'en', { numeric: true }) || a.counter - b.counter;
  const groups = Object.keys(FRAGMENT_TYPES).flatMap((type) => {
    const items = (byType.get(type) ?? []).sort(order);
    if (!items.length) return [];
    const bullets = items.map((f) => `- ${f.text.trim().replace(/\n(?=[^\n]*\S)/g, '\n  ')}`);
    return [[FRAGMENT_TYPES[type], ...bullets].join('\n')];
  });
  return groups.length ? { version: null, date: null, body: normalize(groups.join('\n\n')) } : null;
}

/** Every version with a section releaseSection accepts, in the file's order (newest first). */
export function releaseVersions(changelog: string): string[] {
  const out: string[] = [];
  for (const line of changelog.split('\n')) {
    const m = /^## v(\d+\.\d+\.\d+)(\s|$)/.exec(line.replace(/\r$/, ''));
    if (m && !out.includes(m[1]) && releaseSection(changelog, m[1])) out.push(m[1]);
  }
  return out;
}

// ---- the section's text as blocks ----

export type Inline =
  | { kind: 'text'; text: string }
  | { kind: 'code'; text: string }
  | { kind: 'strong'; children: Inline[] }
  /** `internal`: a path in the console (`/settings#updates`), opened in place; else an http(s) address. */
  | { kind: 'link'; href: string; internal: boolean; children: Inline[] };

export type ItemPart = { kind: 'text'; inlines: Inline[] } | { kind: 'list'; items: ListItem[] };
export interface ListItem {
  /** Its text, then any nested list and any text after it, in order. */
  parts: ItemPart[];
}
export type Block = { kind: 'para'; inlines: Inline[] } | { kind: 'list'; items: ListItem[] };

export type SectionKind = 'new' | 'headsUp' | 'upgrading' | 'fixes' | 'other' | 'underTheHood';
export interface NotesSection {
  kind: SectionKind;
  /** As written: "New", "New (agent 0.3.4)", "Heads-up". */
  title: string;
  blocks: Block[];
}
export interface Notes {
  /** What comes before the first section heading (a release's opening line). */
  intro: Block[];
  /** In the dialog's order: New, Heads-up, Upgrading, Fixes, any other, Under the hood. */
  sections: NotesSection[];
  /** Paragraphs after the sections ("Thanks @… for the reports"). */
  outro: Block[];
}

/** A release's section as the bundled notes carry it: read at build time (markdown.ts parseNotes). */
export interface ParsedSection {
  version: string | null;
  date: string | null;
  notes: Notes;
  /** web/whatsnew/<version>/highlights.json, if the release has one (vite.changelog.ts readHighlights). */
  highlights?: Highlight[];
}

/** The icons a highlight can name: Lucide's names for icons in ui/icons.tsx. */
export const HIGHLIGHT_ICONS = ['sparkles', 'wrench', 'shield-alert', 'triangle-alert', 'circle-arrow-up'] as const;
export type HighlightIcon = (typeof HIGHLIGHT_ICONS)[number];

/** One of a release's highlights, shown above its notes in What's new. */
export interface Highlight {
  title: string;
  text: string;
  icon?: HighlightIcon;
  /** The image's URL in the build (hashed, in the notes' chunk). */
  image?: string;
}

/**
 * A Security section ("Security", "Security (agent 0.5.0)"), which every release with a security fix carries. Keyed on
 * the label, not the kind: Security and "CI / release" are both `other`.
 */
export const isSecurityGroup = (s: Pick<NotesSection, 'title'>): boolean => /^Security\b/.test(s.title);

/** A section's top-level items and paragraphs: what its count says. */
export const sectionSize = (s: NotesSection): number =>
  s.blocks.reduce((n, b) => n + (b.kind === 'list' ? b.items.length : 1), 0);

/** The section headings CHANGELOG.md uses, each alone on its line, with an optional "(…)" or ": text" after it. */
export const LABEL = /^(Upgrading|Heads-up|New|Fixes|Security|Under the hood|CI \/ release)( \([^)]*\))?(?::\s*(.*))?$/;
const KIND: Readonly<Record<string, SectionKind>> = {
  [FRAGMENT_TYPES.new]: 'new',
  [FRAGMENT_TYPES['heads-up']]: 'headsUp',
  [FRAGMENT_TYPES.upgrading]: 'upgrading',
  [FRAGMENT_TYPES.fixes]: 'fixes',
  [FRAGMENT_TYPES['under-the-hood']]: 'underTheHood',
};

/** A labelled part of a release's text, its Markdown not yet read. */
export interface RawSection {
  kind: SectionKind;
  title: string;
  /** The text under the label; a label's own ": text" is its first line, capitalized. */
  text: string;
}

/**
 * A release's text split at its labels: every line LABEL matches whole is a label, wherever it is (Markdown would read
 * a label right under a bullet as more of the bullet). The labels are CHANGELOG.md's own convention, not Markdown;
 * what is under each one is Markdown (markdown.ts).
 */
export function splitSections(body: string): { intro: string; sections: RawSection[] } {
  const intro: string[] = [];
  const parts: { kind: SectionKind; title: string; lines: string[] }[] = [];
  let lines = intro;
  for (const line of body.split('\n')) {
    const label = LABEL.exec(line);
    if (!label) {
      lines.push(line);
      continue;
    }
    lines = label[3] ? [label[3].charAt(0).toUpperCase() + label[3].slice(1)] : [];
    parts.push({ kind: KIND[label[1]] ?? 'other', title: label[1] + (label[2] ?? ''), lines });
  }
  return { intro: intro.join('\n'), sections: parts.map(({ lines, ...s }) => ({ ...s, text: lines.join('\n') })) };
}

/**
 * A link's address as the dialog may open it: an http(s) address, or a path in the console ("/settings#updates", not
 * "//host"). Anything else (javascript:, data:, a repository file such as RELEASING.md) is null, and its label shows
 * as plain text.
 */
export function safeHref(href: string): { href: string; internal: boolean } | null {
  if (/[\s\\]/.test(href)) return null;
  if (/^\/(?!\/)/.test(href)) return { href, internal: true };
  if (!/^https?:\/\//i.test(href)) return null;
  try {
    const u = new URL(href);
    return u.protocol === 'http:' || u.protocol === 'https:' ? { href: u.href, internal: false } : null;
  } catch {
    return null;
  }
}
