// What's new for a run of releases (bundle.ts loadGap): a count per section, then the notes. A run with few items
// reads as one scroll, each release's notes as NotesView shows them; a longer one gets a tab per section, after an
// Overview with each release's opening lines and upgrade steps (digest.ts).
import { useRef, useState } from 'react';
import { defineMessages, FormattedMessage, useIntl, type NoMessageValues } from 'react-intl';
import { fmtDate } from '../ui/format';
import { StatCell, StatGrid } from '../ui/Stats';
import { TabPanel, Tabs } from '../ui/Tabs';
import { releaseNotesUrl, type ReleaseGap } from './bundle';
import { FRAGMENT_TYPES, sectionSize, type NotesSection } from './changelog';
import { COUNTED, type Digest, type DigestKey, type VersionGroup } from './digest';
import { Blocks, Fold, Highlights, NotesView, Section } from './NotesView';

const messages = defineMessages<{ overview: NoMessageValues; sections: NoMessageValues; folded: { title: string; count: number } }>({
  overview: { id: 'whatsNew.release.overview', defaultMessage: 'Overview' },
  sections: { id: 'whatsNew.release.sections', defaultMessage: 'Release notes by section' },
  folded: {
    id: 'whatsNew.release.folded',
    defaultMessage: '{title} ({count})',
    description: 'An older release’s folded section: its title (Upgrading) and how many items it holds',
  },
});

type Tab = 'overview' | DigestKey;

/** The tiles' labels, as CHANGELOG.md labels the sections. */
const TILE: Readonly<Record<DigestKey, string>> = {
  new: FRAGMENT_TYPES.new,
  headsUp: FRAGMENT_TYPES['heads-up'],
  fixes: FRAGMENT_TYPES.fixes,
  security: FRAGMENT_TYPES.security,
  underTheHood: FRAGMENT_TYPES['under-the-hood'],
};

/** A release's heading in a run of several: its version, then its date. */
function VersionHeading({ version, date }: { version: string | null; date?: string | null }) {
  return (
    <h3 className="v2-whatsnew__version">
      <span className="v2-num">{version}</span>
      {date && fmtDate(date) ? (
        <time className="v2-whatsnew__date" dateTime={date}>
          {fmtDate(date)}
        </time>
      ) : null}
    </h3>
  );
}

/** Releases this console has no notes for, each linking its GitHub release. */
function Missing({ versions }: { versions: string[] }) {
  return versions.map((v) => (
    <p key={v} className="v2-whatsnew__missing">
      <FormattedMessage
        id="whatsNew.release.missing"
        defaultMessage="Notes for {version} aren’t in this console. <link>Read them on GitHub ↗</link>"
        values={{
          version: v,
          link: (text) => (
            <a href={releaseNotesUrl({ id: v, version: v })} target="_blank" rel="noopener noreferrer">
              {text}
            </a>
          ),
        }}
      />
    </p>
  ));
}

/** One kind's sections, by release; a section's own title only where it says more than the tab ("CI / release"). */
function GroupPanel({ title, versions, several, onNavigate }: { title: string; versions: VersionGroup[]; several: boolean; onNavigate: () => void }) {
  const body = (s: NotesSection, i: number) =>
    s.title === title ? <Blocks key={i} blocks={s.blocks} onNavigate={onNavigate} /> : <Section key={i} section={s} onNavigate={onNavigate} sub={several} />;
  return versions.map((g) => (
    <div key={g.version} className="v2-whatsnew__release">
      {several ? <VersionHeading version={g.version} /> : null}
      {g.sections.map(body)}
    </div>
  ));
}

/** `d` is digest(gap.sections): the dialog needs it too, for its width. */
export function ReleaseView({ gap, digest: d, onNavigate }: { gap: ReleaseGap; digest: Digest; onNavigate: () => void }) {
  const intl = useIntl();
  const [tab, setTab] = useState<Tab>('overview');
  const top = useRef<HTMLDivElement>(null);
  const several = d.entries.length > 1;
  // Every counted section, a zero included (no security fixes is news too); none for a release with no sections.
  const tiles = d.groups.some((g) => COUNTED.includes(g.key)) ? (
    <StatGrid className="v2-whatsnew__tiles">
      {COUNTED.map((key) => (
        <StatCell key={key} label={TILE[key]} value={d.groups.find((g) => g.key === key)?.size ?? 0} />
      ))}
    </StatGrid>
  ) : null;

  if (d.flat) {
    return (
      <div className="v2-whatsnew">
        {tiles}
        <Missing versions={gap.missing} />
        {gap.sections.map((s) => (
          <div key={s.version ?? 'unreleased'} className="v2-whatsnew__release">
            {several ? <VersionHeading version={s.version} date={s.date} /> : null}
            <Highlights items={s.highlights} />
            <NotesView notes={s.notes} onNavigate={onNavigate} sub={several} />
          </div>
        ))}
      </div>
    );
  }

  const steps = (version: string | null) => d.upgrading.find((g) => g.version === version)?.sections ?? [];
  const overview = d.entries.map((e, i) => {
    const up = steps(e.version);
    const highlights = gap.sections.find((s) => s.version === e.version)?.highlights;
    if (!highlights?.length && !e.headline && !e.intro.length && !up.length) return null;
    return (
      <div key={e.version} className="v2-whatsnew__release">
        {several ? <VersionHeading version={e.version} date={e.date} /> : null}
        <Highlights items={highlights} />
        {e.headline ? <Blocks blocks={[{ kind: 'para', inlines: e.headline }]} onNavigate={onNavigate} /> : null}
        <Blocks blocks={e.intro} onNavigate={onNavigate} />
        {i === 0 ? (
          up.map((s, j) => <Section key={j} section={s} onNavigate={onNavigate} sub={several} />)
        ) : up.length ? (
          <Fold label={intl.formatMessage(messages.folded, { title: up[0].title, count: up.reduce((n, s) => n + sectionSize(s), 0) })}>
            {up.map((s, j) => <Blocks key={j} blocks={s.blocks} onNavigate={onNavigate} />)}
          </Fold>
        ) : null}
      </div>
    );
  });
  const group = d.groups.find((g) => g.key === tab);
  const select = (key: Tab) => {
    setTab(key);
    // The tab row stays at the top of the scrolling notes: a new tab starts at its own top, not where the last one was.
    const el = top.current;
    const body = el?.closest('.v2-modal__body');
    if (el && body) {
      const above = el.getBoundingClientRect().top - body.getBoundingClientRect().top;
      if (above < 0) body.scrollTop += above;
    }
  };
  return (
    <div ref={top} className="v2-whatsnew">
      <div className="v2-whatsnew__tabs">
        <Tabs<Tab>
          idBase="whatsnew"
          size="md"
          aria-label={intl.formatMessage(messages.sections)}
          value={tab}
          onChange={select}
          items={[
            { key: 'overview', label: intl.formatMessage(messages.overview) },
            ...d.groups.map((g) => ({ key: g.key, label: g.title, count: g.size })),
          ]}
        />
      </div>
      <TabPanel idBase="whatsnew" tabKey={tab} key={tab} className="v2-whatsnew">
        {group ? (
          <GroupPanel title={group.title} versions={group.versions} several={several} onNavigate={onNavigate} />
        ) : (
          <>
            {tiles}
            <Missing versions={gap.missing} />
            {overview}
          </>
        )}
      </TabPanel>
    </div>
  );
}
