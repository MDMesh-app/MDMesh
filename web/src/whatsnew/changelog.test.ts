import { execFileSync } from 'node:child_process';
import { readdirSync, readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { compareVersions } from '../data/releaseNotes';
import {
  FRAGMENT_TYPES,
  normalize,
  releaseSection,
  releaseVersions,
  safeHref,
  unreleasedSection,
  type Block,
  type Inline,
  type ListItem,
} from './changelog';
import { lintNotes, parseNotes } from './markdown';

const ROOT = resolve(import.meta.dirname, '../../..');
const CHANGELOG = readFileSync(resolve(ROOT, 'CHANGELOG.md'), 'utf8');
const FRAGMENTS = readdirSync(resolve(ROOT, 'changes')).map((name) => ({ name, text: readFileSync(resolve(ROOT, 'changes', name), 'utf8') }));

const sample = [
  '# Changelog',
  '',
  '## Unreleased',
  '',
  '<!-- pending #120 -->',
  'New',
  '- Something coming.',
  '',
  '## v0.3.10 — 2026-11-04',
  '',
  'Fixes',
  '- Ten.   ',
  '',
  '',
  '- Still ten.',
  '',
  '## v0.3.1 — 2026-09-25',
  '',
  'Fixes',
  '- One.',
  '',
  '### Not a section heading',
  '- Still one.',
  '## v0.3.0',
  '',
  '## Older releases',
  '',
  'See GitHub.',
].join('\n');

describe('the section of a release, as release/changelog-section.sh cuts it', () => {
  it('gives every released section of CHANGELOG.md exactly as the script prints it', () => {
    const versions = releaseVersions(CHANGELOG);
    expect(versions.length).toBeGreaterThan(5);
    for (const v of versions) {
      const script = execFileSync('bash', [resolve(ROOT, 'release/changelog-section.sh'), v], { encoding: 'utf8' });
      expect(`v${v}\n\n${releaseSection(CHANGELOG, v)!.body}\n`).toBe(script);
    }
  });

  it('matches the version exactly: v0.3.1 is not v0.3.10', () => {
    expect(releaseSection(sample, '0.3.1')?.body).toBe('Fixes\n- One.\n\n### Not a section heading\n- Still one.');
    expect(releaseSection(sample, 'v0.3.10')).toEqual({ version: '0.3.10', date: '2026-11-04', body: 'Fixes\n- Ten.\n\n- Still ten.' });
  });

  it('gives nothing where the script refuses: no such section, an empty one, two of them, an HTML comment', () => {
    expect(releaseSection(sample, '0.2.9')).toBeNull();
    expect(releaseSection(sample, '0.3.0')).toBeNull();
    expect(releaseSection(`${sample}\n## v0.3.1\n- Again.`, '0.3.1')).toBeNull();
    expect(releaseSection('## v1.0.0\n- a\n<!-- pending -->\n', '1.0.0')).toBeNull();
    expect(releaseSection(sample, 'latest')).toBeNull();
    expect(releaseVersions(sample)).toEqual(['0.3.10', '0.3.1']);
  });

  it('reads CRLF files as the script does', () => {
    expect(releaseSection('## v1.0.0 — 2026-01-02\r\n\r\nNew\r\n- a  \r\n', '1.0.0')?.body).toBe('New\n- a');
  });

  it('gives Unreleased from the fragments as towncrier renders them, and nothing without one', () => {
    const f = (name: string, text: string) => ({ name, text });
    const section = unreleasedSection([
      f('401.fixes.md', 'Later PR.\n'),
      f('README.md', '# Changelog fragments'),
      f('kiosk.fixes.md', '\nA slug, with a\nsecond line.\n\n'),
      f('99.fixes.md', 'Earlier PR.'),
      f('99.fixes.1.md', 'Its second line.'),
      f('7.new.md', 'Something new.'),
      f('8.typo.md', 'Not a type.'),
      f('9.fixes.md', '  \n'),
    ]);
    expect(section).toEqual({
      version: null,
      date: null,
      body: 'New\n- Something new.\n\nFixes\n- A slug, with a\n  second line.\n- Earlier PR.\n- Its second line.\n- Later PR.',
    });
    expect(unreleasedSection([f('README.md', 'x')])).toBeNull();
  });

  it('has the fragment types of pyproject.toml, in its order', () => {
    const script = "import tomllib, json; t = tomllib.load(open('pyproject.toml', 'rb'))['tool']['towncrier']['type']; "
      + "print(json.dumps({x['directory']: x['name'] for x in t}))";
    const types = JSON.parse(execFileSync('python3', ['-c', script], { cwd: ROOT, encoding: 'utf8' })) as Record<string, string>;
    expect(Object.entries(FRAGMENT_TYPES)).toEqual(Object.entries(types));
  });

  it('normalizes as the script’s norm does', () => {
    expect(normalize('\n\n a \t\r\n\n\n\nb\n\n')).toBe(' a\n\nb');
  });
});

/** Inline marks written back as the Markdown they were read from, so an expectation reads as the notes do. */
const md = (nodes: Inline[]): string =>
  nodes
    .map((n) => {
      if (n.kind === 'text') return n.text;
      if (n.kind === 'code') return `\`${n.text}\``;
      return n.kind === 'strong' ? `**${md(n.children)}**` : `[${md(n.children)}](${n.href})`;
    })
    .join('');
/** A paragraph of plain text. */
const para = (text: string): Block => ({ kind: 'para', inlines: [{ kind: 'text', text }] });
/** A line's inline marks: its paragraph's, as the reader reads it on its own. */
const inline = (text: string): Inline[] => {
  const [b] = parseNotes(text).intro;
  if (b?.kind !== 'para') throw new Error(`not a paragraph: ${JSON.stringify(b)}`);
  return b.inlines;
};
const texts = (item: ListItem) => item.parts.map((p) => (p.kind === 'text' ? md(p.inlines) : `[${p.items.length} items]`));
const list = (b: Block | undefined) => {
  if (b?.kind !== 'list') throw new Error(`not a list: ${JSON.stringify(b)}`);
  return b.items;
};

describe('a section’s text as blocks', () => {
  it('puts the sections in the dialog’s order: New, Heads-up, Upgrading, Fixes, any other, Under the hood', () => {
    const notes = parseNotes(
      ['Upgrading', '- Update.', '', 'Heads-up', '- Careful.', '', 'Under the hood', '- Tests.', '', 'Security', '- Safe.', '', 'Fixes', '- Fixed.', '', 'New (agent 0.3.4)', '- Shiny.'].join('\n'),
    );
    expect(notes.sections.map((s) => [s.kind, s.title])).toEqual([
      ['new', 'New (agent 0.3.4)'],
      ['headsUp', 'Heads-up'],
      ['upgrading', 'Upgrading'],
      ['fixes', 'Fixes'],
      ['other', 'Security'],
      ['underTheHood', 'Under the hood'],
    ]);
    expect(texts(list(notes.sections[0].blocks[0])[0])).toEqual(['Shiny.']);
  });

  it('joins a bullet’s wrapped lines, and nests an indented bullet under its item, with the text after it', () => {
    const lines = [
      'Heads-up',
      '- It also hides the buttons the server',
      '  would refuse:',
      '  - `edit_devices`: device actions and kiosk, Sync',
      '    now.',
      '  - `settings`: Check now.',
      '  Every role still sees what it saw before.',
      '- Second.',
    ];
    // Right under a nested bullet, the line is more of that bullet (CommonMark's lazy continuation, as GitHub shows the
    // release notes); after a blank line it is the outer item's own text, after its list.
    for (const [body, after] of [
      [lines, []],
      [[...lines.slice(0, 6), '', ...lines.slice(6)], ['Every role still sees what it saw before.']],
    ] as const) {
      const notes = parseNotes(body.join('\n'));
      const items = list(notes.sections[0].blocks[0]);
      expect(items).toHaveLength(2);
      expect(texts(items[0])).toEqual(['It also hides the buttons the server would refuse:', '[2 items]', ...after]);
      const nested = items[0].parts[1];
      const last = after.length ? '`settings`: Check now.' : '`settings`: Check now. Every role still sees what it saw before.';
      expect(nested.kind === 'list' && nested.items.map(texts)).toEqual([['`edit_devices`: device actions and kiosk, Sync now.'], [last]]);
      expect(texts(items[1])).toEqual(['Second.']);
    }
  });

  it('keeps an opening line before the sections, a "Label: text" section, and closing thanks after them', () => {
    const notes = parseNotes(
      [
        'A follow-up security release. Please',
        'update every server.',
        '',
        'Fixes',
        '- Fixed.',
        '',
        'Under the hood: agent protocol 1.3 (additive), Node 24',
        'across the build.',
        '',
        'Thanks @someone for the report.',
      ].join('\n'),
    );
    expect(notes.intro).toEqual([para('A follow-up security release. Please update every server.')]);
    expect(notes.sections.map((s) => s.title)).toEqual(['Fixes', 'Under the hood']);
    expect(notes.sections[1].blocks).toEqual([para('Agent protocol 1.3 (additive), Node 24 across the build.')]);
    expect(notes.outro).toEqual([para('Thanks @someone for the report.')]);
  });

  it('keeps a paragraph inside its section when another section follows it', () => {
    const notes = parseNotes(['Upgrading', '- Do X.', '', 'Back up first, then:', '- step two', '', 'Fixes', '- f', '', 'Thanks @a.'].join('\n'));
    expect(notes.sections[0].title).toBe('Upgrading');
    expect(notes.sections[0].blocks).toHaveLength(3);
    expect(notes.sections[0].blocks[1]).toEqual(para('Back up first, then:'));
    expect(notes.sections[1].blocks).toHaveLength(1);
    expect(notes.outro).toEqual([para('Thanks @a.')]);
  });

  it('reads a word that only starts like a heading as text', () => {
    const notes = parseNotes('New installs get a random PIN.\n\nFixes\n- Fixed.');
    expect(notes.intro).toEqual([para('New installs get a random PIN.')]);
  });

  it('parses every released section of CHANGELOG.md and the fragments in changes/ into at least one block', () => {
    const unreleased = unreleasedSection(FRAGMENTS);
    for (const [v, body] of [...releaseVersions(CHANGELOG).map((v) => [v, releaseSection(CHANGELOG, v)!.body]), ...(unreleased ? [['Unreleased', unreleased.body]] : [])]) {
      const n = parseNotes(body);
      expect(n.intro.length + n.sections.length + n.outro.length, v).toBeGreaterThan(0);
    }
  });
});

describe('lintNotes: a mistyped label fails here, not in the dialog', () => {
  it('passes every release since 0.4.0 and the fragments in changes/', () => {
    const unreleased = unreleasedSection(FRAGMENTS);
    const since040 = releaseVersions(CHANGELOG).filter((v) => compareVersions(v, '0.4.0') >= 0);
    expect(since040.length).toBeGreaterThan(3);
    for (const [v, body] of [...since040.map((v) => [v, releaseSection(CHANGELOG, v)!.body]), ...(unreleased ? [['Unreleased', unreleased.body]] : [])]) {
      expect(lintNotes(body), v).toEqual([]);
    }
  });

  it.each([
    ['a label without its closing parenthesis', 'Fixes\n- One.\n\nSecurity (agent 0.7.1\n- A session fix.'],
    ['"Heads up" without its hyphen', 'New\n- One.\n\nHeads up\n- The console moved.'],
    ['a mistyped label on the first line', 'Securty\n- A session fix.\n\nFixes\n- One.'],
    ['a mistyped label with its text, before another section', 'New\n- One.\n\nHeads up: the console moved.\n- Its detail.\n\nFixes\n- Two.'],
    ['a label with nothing under it', 'New\n\nFixes\n- One.'],
    ['a label twice, a qualified one included', 'Security\n- One.\n\nSecurity (agent 0.7.1)\n- Two.'],
    ['a list after the closing lines', 'Fixes\n- One.\n\nThanks to everyone who reported these.\n\n- A stray item.'],
  ])('fails %s', (_, body) => {
    expect(lintNotes(body)).not.toEqual([]);
  });

  it('passes a label with its text on its line, opening and closing lines, and nested lists', () => {
    expect(
      lintNotes('A release for kiosks.\n\nFixes: one thing.\n- Another.\n  - Its detail.\n\nSecurity (agent 0.7.1)\n- A fix.\n\nThanks @someone.'),
    ).toEqual([]);
  });
});

describe('inline marks', () => {
  it('reads `code`, **bold** and links, and leaves unmatched marks as written', () => {
    expect(inline('Set `LEGACY_DEVICE_API=1` **now**, see [the notes](https://github.com/MDMesh-app/MDMesh/releases).')).toEqual([
      { kind: 'text', text: 'Set ' },
      { kind: 'code', text: 'LEGACY_DEVICE_API=1' },
      { kind: 'text', text: ' ' },
      { kind: 'strong', children: [{ kind: 'text', text: 'now' }] },
      { kind: 'text', text: ', see ' },
      { kind: 'link', href: 'https://github.com/MDMesh-app/MDMesh/releases', internal: false, children: [{ kind: 'text', text: 'the notes' }] },
      { kind: 'text', text: '.' },
    ]);
    expect(inline('a ` b ** c [d](')).toEqual([{ kind: 'text', text: 'a ` b ** c [d](' }]);
    expect(inline('**`x` y**')).toEqual([{ kind: 'strong', children: [{ kind: 'code', text: 'x' }, { kind: 'text', text: ' y' }] }]);
  });

  it('keeps only http(s) and console paths as links; any other address shows its label as text', () => {
    expect(inline('[Updates](/settings#updates)')).toEqual([
      { kind: 'link', href: '/settings#updates', internal: true, children: [{ kind: 'text', text: 'Updates' }] },
    ]);
    for (const bad of ['javascript:alert`1`', 'JAVASCRIPT:void0', 'data:text/html,x', '//evil.example/x', 'RELEASING.md', 'mailto:a@b.c', 'vbscript:x']) {
      expect(inline(`[click](${bad})`), bad).toEqual([{ kind: 'text', text: 'click' }]);
    }
    // An address the link syntax doesn't take (parentheses in it) stays text as written, never a link.
    expect(inline('[click](javascript:alert(1))').some((n) => n.kind === 'link')).toBe(false);
    expect(safeHref('https://example.com/a b')).toBeNull();
    expect(safeHref('/\\evil.example')).toBeNull();
    expect(safeHref('http://example.com')).toEqual({ href: 'http://example.com/', internal: false });
  });

  it('never turns text into markup: angle brackets stay text', () => {
    expect(inline('<img src=x onerror=alert(1)>')).toEqual([{ kind: 'text', text: '<img src=x onerror=alert(1)>' }]);
  });
});
