import { useId, useState, type ReactNode } from 'react';
import { defineMessage, useIntl } from 'react-intl';
import { Link } from 'react-router';
import { LinkButton } from '../ui/Button';
import { IconAlert, IconChevronDown, IconCircleArrowUp, IconShield, IconSparkles, IconWrench } from '../ui/icons';
import { sectionSize, type Block, type Highlight, type HighlightIcon, type Inline, type ListItem, type Notes, type NotesSection } from './changelog';
import { sectionKey, type DigestKey } from './digest';

/** The icons a highlight can name (highlights.json). */
const ICONS: Record<HighlightIcon, ReactNode> = {
  sparkles: <IconSparkles />,
  'triangle-alert': <IconAlert />,
  wrench: <IconWrench />,
  'shield-alert': <IconShield />,
  'circle-arrow-up': <IconCircleArrowUp />,
};

/** A section's icon, by the group it counts in; Under the hood has none. */
const ICON: Partial<Record<DigestKey | 'upgrading', ReactNode>> = {
  new: ICONS.sparkles,
  headsUp: ICONS['triangle-alert'],
  fixes: ICONS.wrench,
  security: ICONS['shield-alert'],
  upgrading: ICONS['circle-arrow-up'],
};

/**
 * Which links render as links. `bundled`: the CHANGELOG built into this console (trusted): http(s) and paths in the
 * console. `feed`: text from the release feed at runtime (Settings' notes): https only, as updateStatus.ts's
 * safeReleaseUrl; any other link shows as its label.
 */
export type LinkPolicy = 'bundled' | 'feed';

/** Inline marks as React elements (text is always text: nothing here is HTML). */
export function InlineText({
  inlines,
  onNavigate,
  links = 'bundled',
}: {
  inlines: Inline[];
  onNavigate: () => void;
  links?: LinkPolicy;
}) {
  return <>{renderInline(inlines, onNavigate, links)}</>;
}

function renderInline(nodes: Inline[], onNavigate: () => void, links: LinkPolicy = 'bundled'): ReactNode[] {
  return nodes.map((n, i) => {
    switch (n.kind) {
      case 'text':
        return n.text;
      case 'code':
        return (
          <code key={i} className="v2-whatsnew__code">
            {n.text}
          </code>
        );
      case 'strong':
        return <strong key={i}>{renderInline(n.children, onNavigate, links)}</strong>;
      case 'link':
        if (links === 'feed' && (n.internal || !/^https:/i.test(n.href))) {
          return <span key={i}>{renderInline(n.children, onNavigate, links)}</span>;
        }
        return n.internal ? (
          <Link
            key={i}
            to={n.href}
            // A modified click opens a new tab (the router leaves it to the browser): this tab's dialog stays open.
            onClick={(e) => {
              if (e.button === 0 && !e.metaKey && !e.ctrlKey && !e.shiftKey && !e.altKey) onNavigate();
            }}
          >
            {renderInline(n.children, onNavigate, links)}
          </Link>
        ) : (
          <a key={i} href={n.href} target="_blank" rel="noopener noreferrer">
            {renderInline(n.children, onNavigate, links)}
          </a>
        );
    }
  });
}

/** A notes list, nested lists included. */
export function NotesList({
  items,
  onNavigate,
  className = 'v2-whatsnew__list',
  links = 'bundled',
}: {
  items: ListItem[];
  onNavigate: () => void;
  className?: string;
  links?: LinkPolicy;
}) {
  return (
    <ul className={className}>
      {items.map((item, i) => (
        <li key={i}>
          {item.parts.map((p, j) =>
            p.kind === 'list' ? (
              <NotesList key={j} items={p.items} onNavigate={onNavigate} className={className} links={links} />
            ) : j === 0 ? (
              <InlineText key={j} inlines={p.inlines} onNavigate={onNavigate} links={links} />
            ) : (
              <p key={j} className="v2-whatsnew__more">
                <InlineText inlines={p.inlines} onNavigate={onNavigate} links={links} />
              </p>
            ),
          )}
        </li>
      ))}
    </ul>
  );
}

export function Blocks({ blocks, onNavigate }: { blocks: Block[]; onNavigate: () => void }) {
  return (
    <>
      {blocks.map((b, i) =>
        b.kind === 'list' ? (
          <NotesList key={i} items={b.items} onNavigate={onNavigate} />
        ) : (
          <p key={i} className="v2-whatsnew__p">
            <InlineText inlines={b.inlines} onNavigate={onNavigate} />
          </p>
        ),
      )}
    </>
  );
}

/** A toggle and what it shows: one label either way, aria-expanded says whether it is open (the chevron, to the eye). */
export function Fold({ label, children }: { label: ReactNode; children: ReactNode }) {
  const [open, setOpen] = useState(false);
  const id = useId();
  return (
    <div className="v2-whatsnew__fold">
      <LinkButton className="v2-whatsnew__toggle" aria-expanded={open} aria-controls={id} onClick={() => setOpen((v) => !v)}>
        {label}
        <IconChevronDown className={open ? 'v2-whatsnew__chev is-open' : 'v2-whatsnew__chev'} />
      </LinkButton>
      <div id={id} hidden={!open} className="v2-whatsnew__folded">
        {open ? children : null}
      </div>
    </div>
  );
}

const highlightsLabel = defineMessage({
  id: 'whatsNew.highlights',
  defaultMessage: 'Highlights',
  description: 'The list of a release’s highlights, above its notes',
});

/** A release's highlights (highlights.json), above its notes: each its picture, then its title and text. */
export function Highlights({ items }: { items?: readonly Highlight[] }) {
  const intl = useIntl();
  if (!items?.length) return null;
  return (
    <ul className="v2-whatsnew__highlights" aria-label={intl.formatMessage(highlightsLabel)}>
      {items.map((h, i) => (
        <li key={i} className="v2-whatsnew__highlight">
          {/* The picture shows what the title and text say, so it has no text of its own. */}
          {h.image ? <img className="v2-whatsnew__shot" src={h.image} alt="" loading="lazy" /> : null}
          <p className="v2-whatsnew__highlight-title">
            {h.icon ? ICONS[h.icon] : null}
            {h.title}
          </p>
          <p className="v2-whatsnew__p">{h.text}</p>
        </li>
      ))}
    </ul>
  );
}

/** A section under its heading; `sub` when it sits under a release's own heading (h4, not h3). */
export function Section({ section, onNavigate, sub = false }: { section: NotesSection; onNavigate: () => void; sub?: boolean }) {
  const H = sub ? 'h4' : 'h3';
  // A plain block under its heading, not a landmark: a dialog full of regions is noise to a screen reader.
  return (
    <div className="v2-whatsnew__section">
      <H className="v2-whatsnew__h">
        {ICON[sectionKey(section)]}
        {section.title}
      </H>
      <Blocks blocks={section.blocks} onNavigate={onNavigate} />
    </div>
  );
}

/**
 * A release's notes: its opening lines, its sections in the dialog's order (changelog.ts), then its closing lines.
 * Under the hood is behind a toggle when there is anything else to read. `onNavigate` runs when a link into the
 * console is followed (the dialog closes); `sub` when the release has a heading of its own.
 */
export function NotesView({ notes, onNavigate, sub = false }: { notes: Notes; onNavigate: () => void; sub?: boolean }) {
  const main = notes.sections.filter((s) => s.kind !== 'underTheHood');
  const hood = notes.sections.filter((s) => s.kind === 'underTheHood');
  const fold = hood.length > 0 && (main.length > 0 || notes.intro.length > 0);
  const hoodCount = hood.reduce((n, s) => n + sectionSize(s), 0);
  const sections = (list: NotesSection[]) => list.map((s, i) => <Section key={i} section={s} onNavigate={onNavigate} sub={sub} />);
  return (
    <div className="v2-whatsnew">
      <Blocks blocks={notes.intro} onNavigate={onNavigate} />
      {sections(main)}
      {fold ? <Fold label={`Under the hood (${hoodCount})`}>{sections(hood)}</Fold> : sections(hood)}
      <Blocks blocks={notes.outro} onNavigate={onNavigate} />
    </div>
  );
}
