// The What's new notes plugin: a production build without CHANGELOG.md fails, a dev server or test run only warns.
// node:url's URL: under jsdom the global one isn't the URL fileURLToPath takes.
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { URL as NodeURL, fileURLToPath } from 'node:url';
import { describe, expect, it, vi } from 'vitest';
import { changelogNotes, HIGHLIGHT_IMAGE_MAX, readHighlights } from './vite.changelog.ts';

const INDEX = '\0virtual:mdmesh-changelog';

/** Load the plugin's index module (or `id`) as a build (`production`) or the dev server would, reading `file`. */
function load(file: string, production: boolean, id = INDEX, highlights?: string) {
  const plugin = changelogNotes(undefined, file, highlights);
  (plugin.configResolved as unknown as (c: { isProduction: boolean }) => void)({ isProduction: production });
  const ctx = {
    warn: vi.fn(),
    error: (message: string): never => {
      throw new Error(message);
    },
    addWatchFile: vi.fn(),
  };
  // The plugin defines both hooks as plain functions (not the { handler } form).
  const out = (plugin.load as unknown as (this: typeof ctx, id: string) => string | null).call(ctx, id);
  return { out, ctx };
}

describe('changelogNotes', () => {
  // A path that isn't there, and the repository's own CHANGELOG.md; only the fragments test writes, to a temp dir.
  const missing = fileURLToPath(new NodeURL('./no-such-dir/CHANGELOG.md', import.meta.url));
  const real = fileURLToPath(new NodeURL('../CHANGELOG.md', import.meta.url));

  it('fails a production build when CHANGELOG.md is missing', () => {
    expect(() => load(missing, true)).toThrow(/CHANGELOG\.md not found: a production build needs it/);
  });

  it('only warns in a dev server or test run', () => {
    const { out, ctx } = load(missing, false);
    expect(ctx.warn).toHaveBeenCalledWith(expect.stringContaining('not found'));
    expect(out).toContain('export const versions = [];');
  });

  it('builds the versions from a CHANGELOG.md that is there', () => {
    const { out, ctx } = load(real, true);
    expect(ctx.warn).not.toHaveBeenCalled();
    expect(out).toMatch(/export const versions = \[.*"0\.3\.7"/);
  });

  it('gives a dev build the fragments in changes/ next to CHANGELOG.md as Unreleased, and a production build none', () => {
    const dir = mkdtempSync(join(tmpdir(), 'mdmesh-changelog-'));
    try {
      writeFileSync(join(dir, 'CHANGELOG.md'), '# Changelog\n\n## Unreleased\n\n## v1.0.0\n\n- a\n');
      mkdirSync(join(dir, 'changes'));
      writeFileSync(join(dir, 'changes', 'README.md'), '# Changelog fragments\n');
      const file = join(dir, 'CHANGELOG.md');
      expect(load(file, false).out).toContain('export const hasUnreleased = false;');
      writeFileSync(join(dir, 'changes', '1.fixes.md'), 'A fix.\n');
      expect(load(file, false).out).toContain('export const hasUnreleased = true;');
      // The fragment read into blocks: "Fixes", then "- A fix.".
      const fixes = { kind: 'fixes', title: 'Fixes', blocks: [{ kind: 'list', items: [{ parts: [{ kind: 'text', inlines: [{ kind: 'text', text: 'A fix.' }] }] }] }] };
      expect(load(file, false, `${INDEX}/notes`).out).toContain(JSON.stringify(fixes));
      expect(load(file, true).out).toContain('export const hasUnreleased = false;');
    } finally {
      rmSync(dir, { recursive: true });
    }
  });

  it('bundles a release’s highlights with the notes, each image imported (so hashed), and warns of a version it has no notes for', () => {
    const dir = mkdtempSync(join(tmpdir(), 'mdmesh-highlights-'));
    try {
      writeFileSync(join(dir, 'CHANGELOG.md'), '# Changelog\n\n## Unreleased\n\n## v1.0.0\n\n- a\n');
      const hl = join(dir, 'whatsnew');
      mkdirSync(join(hl, '1.0.0'), { recursive: true });
      mkdirSync(join(hl, '9.9.9'));
      writeFileSync(join(hl, '1.0.0', 'kiosk.png'), 'png');
      writeFileSync(
        join(hl, '1.0.0', 'highlights.json'),
        JSON.stringify([{ title: 'Kiosk', text: 'A kiosk.', icon: 'sparkles', image: 'kiosk.png' }, { title: 'Maps', text: 'Maps.' }]),
      );
      const { out, ctx } = load(join(dir, 'CHANGELOG.md'), true, `${INDEX}/notes`, hl);
      expect(out).toContain(`import image0 from ${JSON.stringify(`${join(hl, '1.0.0', 'kiosk.png')}?url`)};`);
      expect(out).toContain('highlights: [{ ...{"title":"Kiosk","text":"A kiosk.","icon":"sparkles"}, image: image0 }, {"title":"Maps","text":"Maps."}]');
      expect(ctx.warn).toHaveBeenCalledTimes(1);
      expect(ctx.warn).toHaveBeenCalledWith(expect.stringContaining('CHANGELOG.md has no 9.9.9'));
    } finally {
      rmSync(dir, { recursive: true });
    }
  });
});

describe('readHighlights', () => {
  /** `files` written into a release directory, then read: what it gives and what it warned. */
  function read(files: Record<string, string | Buffer>) {
    const dir = mkdtempSync(join(tmpdir(), 'mdmesh-highlights-'));
    try {
      mkdirSync(join(dir, '1.0.0'));
      for (const [name, body] of Object.entries(files)) writeFileSync(join(dir, '1.0.0', name), body);
      const warn = vi.fn();
      const got = readHighlights(dir, '1.0.0', warn, () => {});
      return { got: JSON.parse(JSON.stringify(got).replaceAll(dir, '<dir>')), warn };
    } finally {
      rmSync(dir, { recursive: true });
    }
  }
  const one = (h: object, more: Record<string, string | Buffer> = {}) => read({ 'highlights.json': JSON.stringify([h]), ...more });

  it('reads a list of highlights, the image as its path beside the file', () => {
    const { got, warn } = one({ title: ' Kiosk ', text: 'A kiosk.', icon: 'wrench', image: 'k.webp' }, { 'k.webp': 'x' });
    expect(got).toEqual([{ title: 'Kiosk', text: 'A kiosk.', icon: 'wrench', image: join('<dir>', '1.0.0', 'k.webp') }]);
    expect(warn).not.toHaveBeenCalled();
  });

  it('gives none, without a warning, for a release with no highlights.json', () => {
    const { got, warn } = read({});
    expect(got).toEqual([]);
    expect(warn).not.toHaveBeenCalled();
  });

  it.each([
    ['not JSON', { 'highlights.json': '[{' }, /not JSON/],
    ['not a list', { 'highlights.json': '{"title":"a"}' }, /not a list of highlights/],
    ['an empty list', { 'highlights.json': '[]' }, /not a list of highlights/],
    ['no title', { 'highlights.json': '[{"text":"b"}]' }, /highlight 1 has no title/],
    ['no text', { 'highlights.json': '[{"title":"a","text":" "}]' }, /highlight 1 has no text/],
    ['a field it doesn’t know', { 'highlights.json': '[{"title":"a","text":"b","alt":"c"}]' }, /fields it doesn't know: alt/],
    ['an icon it doesn’t carry', { 'highlights.json': '[{"title":"a","text":"b","icon":"rocket"}]' }, /icon is one of sparkles/],
    ['an image that isn’t there', { 'highlights.json': '[{"title":"a","text":"b","image":"k.png"}]' }, /k\.png not found/],
    ['an image outside its directory', { 'highlights.json': '[{"title":"a","text":"b","image":"../k.png"}]' }, /image is the name of/],
    ['an image that isn’t a picture', { 'highlights.json': '[{"title":"a","text":"b","image":"k.svg"}]', 'k.svg': '<svg/>' }, /image is the name of/],
    [
      'an image over the limit',
      { 'highlights.json': '[{"title":"a","text":"b","image":"k.png"}]', 'k.png': Buffer.alloc(HIGHLIGHT_IMAGE_MAX + 1) },
      /k\.png is 301 KB, over the 300 KB limit/,
    ],
  ])('leaves the release without highlights, with a warning, for %s', (_, files, why) => {
    const { got, warn } = read({ ...files, 'ok.png': 'x' });
    expect(got).toEqual([]);
    expect(warn).toHaveBeenCalledTimes(1);
    expect(warn.mock.calls[0][0]).toMatch(why);
    expect(warn.mock.calls[0][0]).toContain('without highlights');
  });

  it('drops the whole file for one bad highlight among good ones', () => {
    const { got, warn } = read({ 'highlights.json': JSON.stringify([{ title: 'a', text: 'b' }, { title: 'c' }]) });
    expect(got).toEqual([]);
    expect(warn.mock.calls[0][0]).toMatch(/highlight 2 has no text/);
  });
});
