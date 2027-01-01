// applyCssAt: the sheet as it applies at one window and container width. A condition it can't evaluate must throw
// rather than count as false, or a test would read the wrong look and pass or fail for the wrong reason.
import { afterEach, describe, expect, it } from 'vitest';
import { applyCssAt } from './cssAt';

const probe = () => {
  const el = document.createElement('div');
  el.className = 'probe';
  document.body.append(el);
  return el;
};

let sheet: HTMLStyleElement | undefined;
afterEach(() => {
  sheet?.remove();
  document.body.replaceChildren();
});

describe('applyCssAt', () => {
  it('keeps a max-width block at or under its width, and a container block under its width, nested ones too', () => {
    const css = `
      .probe { width: 1px; }
      @media (max-width: 900px) { .probe { width: 2px; } }
      @container box (width < 600px) { .probe { height: 3px; } @media (max-width: 860px) { .probe { height: 4px; } } }`;
    const el = probe();
    sheet = applyCssAt(css, 901);
    expect(getComputedStyle(el).width).toBe('1px');
    sheet.remove();
    sheet = applyCssAt(css, 900, { box: 599 });
    expect([getComputedStyle(el).width, getComputedStyle(el).height]).toEqual(['2px', '3px']);
    sheet.remove();
    sheet = applyCssAt(css, 860, { box: 599 });
    expect(getComputedStyle(el).height).toBe('4px');
    sheet.remove();
    sheet = applyCssAt(css, 860, { box: 600 });
    expect(getComputedStyle(el).height).toBe('auto');
  });

  it('evaluates comma-separated and-joined media queries and still throws if any branch is unknown', () => {
    const css = `
      .probe { width: 1px; }
      @media (max-width: 860px), (hover: none) and (pointer: coarse) { .probe { width: 2px; } }`;
    const el = probe();
    sheet = applyCssAt(css, 900);
    expect(getComputedStyle(el).width).toBe('1px');
    sheet.remove();
    sheet = applyCssAt(css, 860);
    expect(getComputedStyle(el).width).toBe('2px');
    sheet.remove();
    expect(() =>
      applyCssAt('@media (max-width: 860px), (orientation: portrait) { .probe { width: 2px; } }', 390),
    ).toThrow(/can't evaluate/);
  });

  it('throws on a condition it can’t evaluate, at any depth, and leaves nothing in the document', () => {
    const styles = () => document.head.querySelectorAll('style').length;
    const before = styles();
    for (const css of [
      '@media (width <= 900px) { .probe { width: 2px; } }',
      '@media (min-width: 600px) { .probe { width: 2px; } }',
      '@container box (max-width: 600px) { .probe { width: 2px; } }',
      '@container box (width < 600px) { @media (orientation: portrait) { .probe { width: 2px; } } }',
      '@supports (display: grid) { .probe { width: 2px; } }',
    ]) {
      expect(() => applyCssAt(css, 390, { box: 300 }), css).toThrow(/can't evaluate/);
    }
    expect(styles()).toBe(before);
  });
});
