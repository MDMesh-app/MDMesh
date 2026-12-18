// The What's new notes plugin: a production build without CHANGELOG.md fails, a dev server or test run only warns.
// node:url's URL: under jsdom the global one isn't the URL fileURLToPath takes.
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { URL as NodeURL, fileURLToPath } from 'node:url';
import { describe, expect, it, vi } from 'vitest';
import { changelogNotes } from './vite.changelog.ts';

const INDEX = '\0virtual:mdmesh-changelog';

/** Load the plugin's index module (or `id`) as a build (`production`) or the dev server would, reading `file`. */
function load(file: string, production: boolean, id = INDEX) {
  const plugin = changelogNotes(undefined, file);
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
});
