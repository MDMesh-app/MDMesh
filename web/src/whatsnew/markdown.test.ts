// The Markdown reader (markdown.ts) against the hand-rolled one it replaced: testdata/old-reader.json is that reader's
// output for every release CHANGELOG.md had when it went (0.6.4 and older), inline marks read. Each release must read
// the same, apart from the differences listed here, each one CommonMark's reading, as GitHub shows the release notes.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { releaseSection, type Notes } from './changelog';
import { parseNotes } from './markdown';
import OLD from './testdata/old-reader.json';

const CHANGELOG = readFileSync(resolve(import.meta.dirname, '../../../CHANGELOG.md'), 'utf8');

describe('the Markdown reader against the one it replaced', () => {
  it.each(Object.keys(OLD))('reads %s as the old reader did', (v) => {
    const section = releaseSection(CHANGELOG, v);
    expect(section, v).not.toBeNull();
    expect(parseNotes(section!.body)).toEqual((OLD as Record<string, Notes>)[v]);
  });
});
