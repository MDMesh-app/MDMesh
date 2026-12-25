// Sizes a narrow screen depends on, read from the sheets as they apply at a width (jsdom lays nothing out).
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import { applyCssAt } from '../test/cssAt';

const css = (file: string) => readFileSync(resolve(import.meta.dirname, file), 'utf8');
const token = (name: string) => Number(new RegExp(`^\\s*${name}: (\\d+)px`, 'm').exec(css('../tokens.css'))![1]);

let sheets: HTMLStyleElement[] = [];
afterEach(() => {
  sheets.forEach((s) => s.remove());
  sheets = [];
  document.body.innerHTML = '';
});

/** Puts `html` in the page with `files` as they apply at `width`. */
function show(html: string, width: number, ...files: string[]) {
  document.body.innerHTML = `<div class="v2">${html}</div>`;
  sheets = files.map((f) => applyCssAt(css(f), width));
}

describe('the room html keeps for the pinned bars (2.4.11)', () => {
  const BAR = '<div class="v2-mobilebar"></div>';
  const MENU = '<nav class="v2-secnav"></nav>';
  const LINE = 1;
  it.each([
    ['the top bar', 390, BAR, () => token('--topbar-h')],
    ['the top bar and the section menu', 390, BAR + MENU, () => token('--topbar-h') + token('--touch') + LINE],
    ['the section menu alone', 880, MENU, () => token('--control-lg') + LINE],
  ])('clears %s at %i', (_, width, html, bars) => {
    show(html, width, 'AppShell.css', 'SectionNav.css');
    expect(parseFloat(getComputedStyle(document.documentElement).scrollPaddingTop)).toBeGreaterThanOrEqual(bars() + 4);
  });
});

it('a Select’s list is never wider than the screen, and a long option wraps', () => {
  show('<div class="v2-listbox"><div class="v2-listbox__item"></div></div>', 390, 'Input.css');
  expect(getComputedStyle(document.querySelector('.v2-listbox')!).maxWidth).toBe(`${window.innerWidth - 16}px`);
  expect(getComputedStyle(document.querySelector('.v2-listbox__item')!).overflowWrap).toBe('anywhere');
});

it('a placeholder with a width of its own stays inside its box', () => {
  show('<span class="v2-skel" style="width: 12em"></span>', 1440, 'Skeleton.css');
  expect(getComputedStyle(document.querySelector('.v2-skel')!).maxWidth).toBe('100%');
});
