// The section menu's look (note 14, F4b): on a wide screen a quiet rail on the side nav's edge, its current item
// marked by an ink bar on the left; on a phone a line menu with the current item underlined. jsdom lays nothing out,
// but it parses the sheet, matches selectors and cascades them (specificity, order, var()), so each test reads the
// computed style of the real markup. jsdom ignores @media, so `applyAt` applies the sheet as it stands at one width:
// the blocks that hold there unwrapped, the rest dropped. A later rule that undoes a checked look fails here as it
// would in a browser.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import type { CSSProperties } from 'react';
import { cleanup, render } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it } from 'vitest';
import { SectionLayout, SectionNav } from './SectionNav';

const CSS = readFileSync(resolve(import.meta.dirname, 'SectionNav.css'), 'utf8');
// Stand-ins for the tokens the checks read, so a value can be told apart from a default.
const TOKENS = {
  '--ink': 'rgb(1, 2, 3)',
  '--line-soft': 'rgb(4, 5, 6)',
  '--page-gutter': '24px',
  '--indicator': '2px',
  '--hairline': '1px',
} as CSSProperties;

/** Whether an @media condition holds at `width` on a screen with a mouse: max-width and hover, nothing else. */
function holds(media: string, width: number): boolean {
  const max = /^\(max-width: (\d+)px\)$/.exec(media);
  if (max) return width <= Number(max[1]);
  return media === '(hover: hover)';
}

let sheet: HTMLStyleElement | undefined;
afterEach(() => {
  cleanup();
  sheet?.remove();
});

/** The sheet as it applies at `width`. */
function applyAt(width: number) {
  sheet?.remove();
  const parsed = document.createElement('style');
  parsed.textContent = CSS;
  document.head.append(parsed);
  const rules = [...parsed.sheet!.cssRules].flatMap((r) =>
    r instanceof CSSMediaRule ? (holds(r.media.mediaText, width) ? [...r.cssRules] : []) : [r],
  );
  parsed.remove();
  sheet = document.createElement('style');
  sheet.textContent = rules.map((r) => r.cssText).join('\n');
  document.head.append(sheet);
}

function renderNav() {
  cleanup();
  const items = [
    { id: 'a', label: 'General' },
    { id: 'b', label: 'Kiosk' },
  ];
  const { container } = render(
    <MemoryRouter>
      <div className="v2" style={TOKENS}>
        <SectionLayout nav={<SectionNav items={items} activeId="b" aria-label="Sections" />}>
          <section id="a" />
          <section id="b" />
        </SectionLayout>
      </div>
    </MemoryRouter>,
  );
  const [other, current] = [...container.querySelectorAll('.v2-secnav__item')];
  return {
    layout: getComputedStyle(container.querySelector('.v2-seclayout')!),
    rail: getComputedStyle(container.querySelector('.v2-seclayout__nav')!),
    menu: getComputedStyle(container.querySelector('.v2-secnav')!),
    other: getComputedStyle(other),
    current: getComputedStyle(current),
    underline: getComputedStyle(current, '::after'),
  };
}

describe('SectionNav look', () => {
  it('sets the rail on the side nav’s edge: it takes the page’s left gutter and is 160px wide', () => {
    applyAt(1440);
    const { rail, menu } = renderNav();
    expect(rail.marginLeft).toBe('-24px');
    expect(rail.flexBasis).toBe('160px');
    // The rail draws no line of its own.
    expect([menu.borderRightStyle, menu.borderBottomStyle, menu.borderLeftStyle]).toEqual(['none', 'none', 'none']);
  });

  it('keeps the rail beside the content at every width above the line menu, so it never wraps over it', () => {
    for (const width of [901, 1000, 1047, 1100, 1440]) {
      applyAt(width);
      expect(renderNav().layout.flexWrap, `${width}px`).toBe('nowrap');
    }
    applyAt(900);
    expect(renderNav().layout.flexWrap).toBe('wrap');
  });

  it('marks the current section with an ink bar on its left edge, not a fill', () => {
    applyAt(1440);
    const { current, other } = renderNav();
    expect([current.borderLeftWidth, current.borderLeftStyle, current.borderLeftColor]).toEqual(['2px', 'solid', 'rgb(1, 2, 3)']);
    expect(current.backgroundColor).toBe('rgba(0, 0, 0, 0)');
    expect([other.borderLeftWidth, other.borderLeftColor]).toEqual(['2px', 'rgba(0, 0, 0, 0)']);
  });

  it('is a line menu on a phone: no bar, the current item underlined in ink over the menu’s line', () => {
    applyAt(390);
    const { menu, current, underline } = renderNav();
    expect([menu.borderBottomWidth, menu.borderBottomStyle, menu.borderBottomColor]).toEqual(['1px', 'solid', 'rgb(4, 5, 6)']);
    expect(current.borderLeftWidth).toBe('0px');
    expect([underline.content, underline.height, underline.backgroundColor]).toEqual(['""', '2px', 'rgb(1, 2, 3)']);
  });
});
