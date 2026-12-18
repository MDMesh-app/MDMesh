// The section menu's look (note 14, F4b): on a wide screen a quiet rail on the side nav's edge, its current item
// marked by an ink bar on the left; on a phone a line menu with the current item underlined. jsdom lays nothing out,
// so these read the rules the layout comes from.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';

const css = readFileSync(resolve(import.meta.dirname, 'SectionNav.css'), 'utf8');
const phoneAt = css.indexOf('@media (max-width: 900px)');
const wide = css.slice(0, phoneAt);
const phone = css.slice(phoneAt, css.indexOf('@media', phoneAt + 1));
/** The declarations of `selector`'s rule in `sheet` (the first match). */
const rule = (sheet: string, selector: string) => {
  const at = sheet.indexOf(`${selector} {`);
  expect(at, selector).toBeGreaterThanOrEqual(0);
  return sheet.slice(at, sheet.indexOf('}', at));
};

describe('SectionNav look', () => {
  it('sets the rail on the side nav’s edge: it takes the page’s left gutter and is 160px wide', () => {
    const nav = rule(wide, '.v2 .v2-seclayout__nav');
    expect(nav).toMatch(/margin-left:\s*calc\(-1 \* var\(--page-gutter\)\)/);
    expect(nav).toMatch(/flex:\s*0 0 160px/);
    // The rail draws no line of its own.
    expect(rule(wide, '.v2 .v2-secnav')).not.toMatch(/border/);
  });

  it('marks the current section with an ink bar on its left edge, not a fill', () => {
    expect(rule(wide, '.v2 .v2-secnav__item')).toMatch(/border-left:\s*var\(--indicator\) solid transparent/);
    const current = rule(wide, '.v2 .v2-secnav__item.is-current');
    expect(current).toMatch(/border-left-color:\s*var\(--ink\)/);
    expect(current).not.toMatch(/background/);
  });

  it('is a line menu on a phone: no bar, the current item underlined in ink over the menu’s line', () => {
    expect(rule(phone, '.v2 .v2-secnav')).toMatch(/border-bottom:\s*var\(--hairline\) solid var\(--line-soft\)/);
    expect(rule(phone, '.v2 .v2-secnav__item')).toMatch(/border-left:\s*0/);
    const underline = rule(phone, '.v2 .v2-secnav__item.is-current::after');
    expect(underline).toMatch(/height:\s*var\(--indicator\)/);
    expect(underline).toMatch(/background:\s*var\(--ink\)/);
  });
});
