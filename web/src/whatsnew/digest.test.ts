// A run of releases as What's new counts and groups them (digest.ts), on made-up notes and on every section of the
// real CHANGELOG.md.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { releaseSection, releaseVersions, type Block, type ParsedSection } from './changelog';
import { parseNotes } from './markdown';
import { digest, FLAT_UP_TO } from './digest';

const CHANGELOG = readFileSync(resolve(import.meta.dirname, '../../../CHANGELOG.md'), 'utf8');
const section = (version: string, ...lines: string[]): ParsedSection => ({ version, date: null, notes: parseNotes(lines.join('\n')) });
const bullets = (n: number, what = 'Item') => Array.from({ length: n }, (_, i) => `- ${what} ${i + 1}.`);

describe('digest', () => {
  it('sums each section across the run, newest release first, Upgrading apart and never counted', () => {
    const d = digest([
      section('0.6.2', 'Upgrading', '- Update.', '', 'Fixes', '- A.', '- B.', '', 'New (agent 0.6.2)', '- C.'),
      section('0.6.1', 'New', '- D.', '', 'Heads-up', '- E.', '', 'Fixes', '- F.', '', 'Under the hood', '- G.'),
    ]);
    expect(d.entries.map((e) => e.version)).toEqual(['0.6.2', '0.6.1']);
    expect(d.groups.map((g) => [g.title, g.size])).toEqual([
      ['New', 2],
      ['Heads-up', 1],
      ['Fixes', 3],
      ['Under the hood', 1],
    ]);
    // "New (agent 0.6.2)" is New, under its own title.
    expect(d.groups[0].versions.map((v) => [v.version, v.sections.map((s) => s.title)])).toEqual([
      ['0.6.2', ['New (agent 0.6.2)']],
      ['0.6.1', ['New']],
    ]);
    expect(d.upgrading.map((v) => v.version)).toEqual(['0.6.2']);
  });

  it('counts Security by its label, and puts any other label ("CI / release") Under the hood', () => {
    // parseNotes gives Security and "CI / release" the same kind: the label decides.
    const d = digest([section('0.3.1', 'Security (agent 0.3.1)', '- S.', '', 'CI / release', '- R.', '- Q.')]);
    expect(d.groups.map((g) => [g.key, g.size, g.versions[0].sections[0].title])).toEqual([
      ['security', 1, 'Security (agent 0.3.1)'],
      ['underTheHood', 2, 'CI / release'],
    ]);
  });

  it('reads a release with no sections as its intro alone: no groups, flat', () => {
    const d = digest([section('0.3.0', 'The first release.', '', 'It has no sections.')]);
    expect(d.groups).toEqual([]);
    expect(d.entries[0].headline).toEqual([{ kind: 'text', text: 'The first release.' }]);
    expect(d.entries[0].intro).toEqual([{ kind: 'para', inlines: [{ kind: 'text', text: 'It has no sections.' }] }]);
    expect(d.flat).toBe(true);
  });

  it(`reads flat up to ${FLAT_UP_TO} counted items, Upgrading and Under the hood not counted`, () => {
    const at = (n: number) =>
      digest([section('0.6.1', 'Upgrading', ...bullets(5), '', 'Fixes', ...bullets(n), '', 'Under the hood', ...bullets(5))]);
    expect(at(FLAT_UP_TO).flat).toBe(true);
    expect(at(FLAT_UP_TO + 1).flat).toBe(false);
  });

  it('keeps every block of every released section exactly once', () => {
    const blocks = (bs: Block[]) => bs.map((b) => JSON.stringify(b));
    for (const v of releaseVersions(CHANGELOG)) {
      const s = releaseSection(CHANGELOG, v)!;
      const notes = parseNotes(s.body);
      const d = digest([{ version: s.version, date: s.date, notes }]);
      const e = d.entries[0];
      const shown = [
        ...(e.headline ? blocks([{ kind: 'para', inlines: e.headline }]) : []),
        ...blocks(e.intro),
        ...[...d.upgrading, ...d.groups.flatMap((g) => g.versions)].flatMap((g) => g.sections.flatMap((x) => blocks(x.blocks))),
      ];
      const all = [...notes.intro, ...notes.sections.flatMap((x) => x.blocks), ...notes.outro];
      expect(shown.sort(), v).toEqual(blocks(all).sort());
    }
  });
});
