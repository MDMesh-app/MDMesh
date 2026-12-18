// A release's notes read into blocks (changelog.ts) with mdast-util-from-markdown, a CommonMark reader. It runs at
// build time for the bundled notes (vite.changelog.ts), and in its own lazy chunk for the release feed's notes, which
// only Settings and the sidebar read (data/releaseNotes.ts). The labels ("New", "Fixes") are CHANGELOG.md's own
// convention (changelog.ts splitSections); what is under them is Markdown. The dialog shows paragraphs, "- " lists
// (nested), **bold**, `code` and safe links; anything else Markdown finds is kept as the text it was written as.
import type { ListItem as MdListItem, Nodes, PhrasingContent, RootContent } from 'mdast';
import { fromMarkdown } from 'mdast-util-from-markdown';
import { LABEL, safeHref, splitSections, type Block, type Inline, type ItemPart, type Notes, type NotesSection, type SectionKind } from './changelog.ts';

const RANK: Readonly<Record<SectionKind, number>> = { new: 0, headsUp: 1, upgrading: 2, fixes: 3, other: 4, underTheHood: 5 };

/** A Markdown text's blocks; `src` is that text, for the nodes kept as written. */
function blocks(src: string): Block[] {
  /** A node as it is written, its lines joined by a space. */
  const written = (n: Nodes): Inline => ({
    kind: 'text',
    text: src.slice(n.position!.start.offset, n.position!.end.offset).replace(/[ \t]*\n\s*/g, ' '),
  });
  const phrasing = (nodes: PhrasingContent[]): Inline[] =>
    nodes.flatMap((n): Inline[] => {
      switch (n.type) {
        case 'text':
          return [{ kind: 'text', text: n.value.replace(/\n/g, ' ') }];
        case 'break':
          return [{ kind: 'text', text: ' ' }];
        case 'inlineCode':
          return [{ kind: 'code', text: n.value }];
        case 'strong':
          return [{ kind: 'strong', children: phrasing(n.children) }];
        case 'emphasis': {
          // Not shown as emphasis: its marks stay, around what is inside them.
          const mark: Inline = { kind: 'text', text: src[n.position!.start.offset!] };
          return [mark, ...phrasing(n.children), mark];
        }
        case 'link': {
          const safe = safeHref(n.url);
          return safe ? [{ kind: 'link', ...safe, children: phrasing(n.children) }] : phrasing(n.children);
        }
        default:
          return [written(n)];
      }
    });
  const item = (li: MdListItem): { parts: ItemPart[] } => ({
    parts: li.children.map((c): ItemPart => {
      if (c.type === 'list') return { kind: 'list', items: c.children.map(item) };
      return { kind: 'text', inlines: merge(c.type === 'paragraph' ? phrasing(c.children) : [written(c)]) };
    }),
  });
  const block = (n: RootContent): Block => {
    if (n.type === 'list' && !n.ordered) return { kind: 'list', items: n.children.map(item) };
    return { kind: 'para', inlines: merge(n.type === 'paragraph' ? phrasing(n.children) : [written(n)]) };
  };
  return fromMarkdown(src).children.map(block);
}

/** Neighbouring text joined into one. */
function merge(nodes: Inline[]): Inline[] {
  const out: Inline[] = [];
  for (const n of nodes) {
    const last = out[out.length - 1];
    if (n.kind === 'text' && last?.kind === 'text') out[out.length - 1] = { kind: 'text', text: last.text + n.text };
    else if (n.kind !== 'text' || n.text) out.push(n.kind === 'strong' || n.kind === 'link' ? { ...n, children: merge(n.children) } : n);
  }
  return out;
}

/**
 * A release section's text as blocks, its sections in the dialog's order. The closing lines ("Thanks @… for the
 * reports") are the last section's, from its first paragraph after anything else in it.
 */
export function parseNotes(body: string): Notes {
  const split = splitSections(body);
  const sections: NotesSection[] = split.sections.map((s) => ({ kind: s.kind, title: s.title, blocks: blocks(s.text) }));
  const last = sections[sections.length - 1];
  const from = last ? last.blocks.findIndex((b, i) => i > 0 && b.kind === 'para') : -1;
  const outro = from > 0 ? last.blocks.splice(from) : [];
  const ordered = sections
    .filter((s) => s.blocks.length)
    .map((s, i) => ({ s, i }))
    .sort((a, b) => RANK[a.s.kind] - RANK[b.s.kind] || a.i - b.i)
    .map(({ s }) => s);
  return { intro: blocks(split.intro), sections: ordered, outro };
}

/** Inline marks as plain text, as written (lintNotes' messages). */
const plain = (nodes: Inline[]): string =>
  nodes.map((n) => (n.kind === 'text' ? n.text : n.kind === 'code' ? `\`${n.text}\`` : plain(n.children))).join('');

/**
 * What in a release's notes the dialog would show wrong, most likely a mistyped label (any line that isn't a label is
 * text): a label with nothing under it, a label twice ("New (agent …)" is "New"), a paragraph inside a section or a
 * list after the closing lines, and a paragraph of 1-3 words with no end punctuation. Run by the tests over every
 * release since 0.4.0 and the fragments (markdown.test.ts), never in the UI.
 */
export function lintNotes(body: string): string[] {
  const problems: string[] = [];
  const seen = new Set<string>();
  /** Sections whose label line carries their first paragraph ("Fixes: one thing"). */
  const inline = new Set<string>();
  let open: { line: string; filled: boolean } | null = null;
  const close = () => open && !open.filled && problems.push(`"${open.line}" has nothing under it`);
  for (const line of body.split('\n')) {
    const label = LABEL.exec(line);
    if (!label) {
      if (open && line.trim()) open.filled = true;
      continue;
    }
    close();
    if (seen.has(label[1])) problems.push(`"${label[1]}" is there twice`);
    seen.add(label[1]);
    if (label[3]) inline.add(label[1] + (label[2] ?? ''));
    open = { line, filled: !!label[3] };
  }
  close();
  const notes = parseNotes(body);
  const paras = (blocks: Block[]) => blocks.flatMap((b) => (b.kind === 'para' ? [plain(b.inlines)] : []));
  for (const s of notes.sections) {
    for (const t of paras(s.blocks).slice(inline.has(s.title) ? 1 : 0)) problems.push(`"${t}" is a paragraph in ${s.title}`);
  }
  if (notes.outro.some((b) => b.kind === 'list')) problems.push('a list comes after the closing lines');
  for (const t of [...paras(notes.intro), ...notes.sections.flatMap((s) => paras(s.blocks)), ...paras(notes.outro)]) {
    if (t.split(/\s+/).length <= 3 && !/[.!?:…]$/.test(t)) problems.push(`"${t}" reads as a label`);
  }
  return problems;
}
