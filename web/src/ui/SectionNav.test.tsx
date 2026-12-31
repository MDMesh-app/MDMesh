// The section menu's look (note 14, F4b): on a wide screen a quiet rail on the side nav's edge, its current item
// marked by an ink bar on the left; on a phone a line menu with the current item underlined. Each test reads the
// computed style of the real markup with the sheet as it applies at one width (`applyCssAt`).
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import type { CSSProperties } from 'react';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { applyCssAt } from '../test/cssAt';
import { markProgrammaticScroll } from './scrollToProblem';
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

let sheet: HTMLStyleElement | undefined;
afterEach(() => {
  cleanup();
  sheet?.remove();
});

function applyAt(width: number) {
  sheet?.remove();
  sheet = applyCssAt(CSS, width);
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
  const menuEl = container.querySelector('.v2-secnav')!;
  const [other, current] = [...container.querySelectorAll('.v2-secnav__item')];
  return {
    layout: getComputedStyle(container.querySelector('.v2-seclayout')!),
    rail: getComputedStyle(container.querySelector('.v2-seclayout__nav')!),
    content: getComputedStyle(container.querySelector('.v2-seclayout__content')!),
    menu: getComputedStyle(menuEl),
    indicator: getComputedStyle(menuEl, '::before'),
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
    // The rail keeps a soft hairline on its left edge and no border on its right or bottom.
    expect([menu.borderRightStyle, menu.borderBottomStyle, menu.borderLeftStyle]).toEqual(['none', 'none', 'solid']);
  });

  it('keeps the rail beside the content at every width above the line menu, so it never wraps over it', () => {
    for (const width of [901, 1000, 1047, 1100, 1440]) {
      applyAt(width);
      expect(renderNav().layout.flexWrap, `${width}px`).toBe('nowrap');
    }
    applyAt(900);
    const { layout, content } = renderNav();
    expect(layout.flexWrap).toBe('wrap');
    // A full basis puts the content on a line of its own under the menu, whatever the gutter and gap.
    expect(content.flexBasis).toBe('100%');
  });

  it('marks the current section with a gliding ink bar on its left edge, not a fill', () => {
    applyAt(1440);
    const { indicator, current, other } = renderNav();
    expect([indicator.content, indicator.width, indicator.backgroundColor, indicator.opacity]).toEqual([
      '""', '2px', 'rgb(1, 2, 3)', '1',
    ]);
    expect(current.backgroundColor).toBe('rgba(0, 0, 0, 0)');
    expect([other.borderLeftWidth, other.borderLeftColor]).toEqual(['2px', 'rgba(0, 0, 0, 0)']);
  });

  it('is a line menu on a phone: no bar, the current item underlined in ink over the menu’s line', () => {
    applyAt(390);
    const { menu, indicator, current } = renderNav();
    expect([menu.borderBottomWidth, menu.borderBottomStyle, menu.borderBottomColor]).toEqual(['1px', 'solid', 'rgb(4, 5, 6)']);
    expect(current.borderLeftWidth).toBe('0px');
    expect([indicator.content, indicator.height, indicator.backgroundColor, indicator.opacity]).toEqual([
      '""', '2px', 'rgb(1, 2, 3)', '1',
    ]);
  });
});

describe('SectionNav scroll-spy and pin release', () => {
  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  function setupScrollPage(docTops: Record<string, number>, scrollHeight: number, innerHeight: number, initialEntry = '/') {
    let scrollY = 0;
    Object.defineProperty(window, 'innerHeight', { configurable: true, value: innerHeight });
    Object.defineProperty(window, 'scrollY', { configurable: true, get: () => scrollY });
    Object.defineProperty(document.documentElement, 'scrollHeight', { configurable: true, value: scrollHeight });
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation((cb) => {
      cb(0);
      return 0;
    });
    const items = Object.keys(docTops).map((id) => ({ id, label: id.toUpperCase() }));
    render(
      <MemoryRouter initialEntries={[initialEntry]}>
        <div className="v2">
          <SectionLayout nav={<SectionNav items={items} aria-label="Sections" />}>
            {items.map((it) => (
              <section key={it.id} id={it.id} />
            ))}
          </SectionLayout>
        </div>
      </MemoryRouter>,
    );
    for (const [id, top] of Object.entries(docTops)) {
      const el = document.getElementById(id)!;
      el.getBoundingClientRect = () => ({ top: top - scrollY, bottom: top - scrollY + 200, left: 0, right: 600, width: 600, height: 200, x: 0, y: top - scrollY, toJSON: () => ({}) });
    }
    const scrollTo = (y: number) => {
      scrollY = y;
      act(() => {
        window.dispatchEvent(new Event('scroll'));
      });
    };
    scrollTo(0);
    const currentHref = () =>
      document.querySelector('.v2-secnav [aria-current="location"]')?.getAttribute('href') ?? null;
    return { scrollTo, currentHref };
  }

  it('activates short tail sections progressively instead of skipping and teleporting on the last 2px', () => {
    // Viewport 900, scrollHeight 2200 -> maxScrollY = 1300.
    // Tail sections c (1750) and d (2000) can never reach y <= 120 because maxScrollY + 120 = 1420.
    const { scrollTo, currentHref } = setupScrollPage({ a: 100, b: 900, c: 1750, d: 2000 }, 2200, 900);
    expect(currentHref()).toBe('#a');

    scrollTo(820);
    expect(currentHref()).toBe('#b');

    // Mid-tail scroll activates #c BEFORE reaching the bottom deadzone!
    scrollTo(1160);
    expect(currentHref()).toBe('#c');

    // Near the bottom activates #d cleanly.
    scrollTo(1290);
    expect(currentHref()).toBe('#d');
  });

  it('releases a clicked pin when the user drags the scrollbar after the jump settles', () => {
    vi.useFakeTimers();
    const { scrollTo, currentHref } = setupScrollPage({ a: 100, b: 900, c: 1750, d: 2000 }, 2200, 900);

    // Click #c in the nav -> pins #c.
    fireEvent.click(screen.getByRole('link', { name: 'C' }));
    expect(currentHref()).toBe('#c');

    // Programmatic jump scrolls toward #c and settles.
    scrollTo(1200);
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(currentHref()).toBe('#c');

    // User drags the scrollbar back up to #a (scroll events only — no wheel/touch/keydown).
    scrollTo(0);
    expect(currentHref()).toBe('#a');
  });

  it('keeps a deep-linked #hash pin active during late programmatic re-scrolls from layout growth', () => {
    vi.useFakeTimers();
    const { scrollTo, currentHref } = setupScrollPage({ a: 100, b: 900, c: 1750, d: 2000 }, 2200, 900, '/configurations/1#c');
    expect(currentHref()).toBe('#c');

    // Initial settle elapses (> 160ms).
    act(() => {
      vi.advanceTimersByTime(500);
    });
    expect(currentHref()).toBe('#c');

    // Async section above grows and AppShell's useHashTarget re-scrolls via markProgrammaticScroll().
    markProgrammaticScroll();
    scrollTo(920);
    expect(currentHref()).toBe('#c');

    // Once that re-scroll settles and programmatic window expires, a real scrollbar drag releases the pin.
    act(() => {
      vi.advanceTimersByTime(300);
    });
    scrollTo(0);
    expect(currentHref()).toBe('#a');
  });
});

describe('SectionNav nested sub-anchors', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('shows sub-anchors only under the active section on desktop, hides them on mobile, and tracks scroll & clicks', () => {
    let scrollY = 0;
    Object.defineProperty(window, 'innerHeight', { configurable: true, value: 900 });
    Object.defineProperty(window, 'scrollY', { configurable: true, get: () => scrollY });
    Object.defineProperty(document.documentElement, 'scrollHeight', { configurable: true, value: 2400 });
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation((cb) => {
      cb(0);
      return 0;
    });

    const items = [
      {
        id: 'identity',
        label: 'Identity',
        children: [
          { id: 'identity-console', label: 'Console identity' },
          { id: 'identity-branding', label: 'Device branding', meta: '2' },
        ],
      },
      {
        id: 'security',
        label: 'Security',
        meta: '3',
        children: [
          { id: 'security-hardware', label: 'Hardware & USB', meta: '2' },
          { id: 'security-apps', label: 'App installs', meta: '1' },
        ],
      },
    ];

    applyAt(1440);
    const { container } = render(
      <MemoryRouter>
        <div className="v2" style={TOKENS}>
          <SectionLayout nav={<SectionNav items={items} aria-label="Sections" />}>
            <section id="identity">
              <div id="identity-console" />
              <div id="identity-branding" />
            </section>
            <section id="security">
              <div id="security-hardware" />
              <div id="security-apps" />
            </section>
          </SectionLayout>
        </div>
      </MemoryRouter>,
    );

    const tops: Record<string, number> = {
      identity: 100,
      'identity-console': 140,
      'identity-branding': 420,
      security: 1000,
      'security-hardware': 1040,
      'security-apps': 1420,
    };
    for (const [id, top] of Object.entries(tops)) {
      const el = document.getElementById(id)!;
      el.getBoundingClientRect = () => ({
        top: top - scrollY,
        bottom: top - scrollY + 240,
        left: 0,
        right: 600,
        width: 600,
        height: 240,
        x: 0,
        y: top - scrollY,
        toJSON: () => ({}),
      });
    }

    const scrollTo = (y: number) => {
      scrollY = y;
      act(() => {
        window.dispatchEvent(new Event('scroll'));
      });
    };

    scrollTo(0);
    // Identity is active so its sub-anchors render and Security's do not.
    expect(screen.getByRole('link', { name: 'Console identity' })).toBeTruthy();
    expect(screen.getByRole('link', { name: /Device branding/ })).toBeTruthy();
    expect(screen.queryByRole('link', { name: /Hardware & USB/ })).toBeNull();
    expect(getComputedStyle(container.querySelector('.v2-secnav__sub')!).display).toBe('flex');

    // Scrolling into the second Identity sub-band highlights Device branding while keeping Identity current.
    scrollTo(360);
    expect(screen.getByRole('link', { name: 'Identity' }).getAttribute('aria-current')).toBe('location');
    expect(screen.getByRole('link', { name: /Device branding/ }).getAttribute('aria-current')).toBe('location');
    expect(screen.getByRole('link', { name: 'Console identity' }).getAttribute('aria-current')).toBeNull();

    // Clicking Security expands its sub-anchors, and clicking App installs pins & focuses that band.
    fireEvent.click(screen.getByRole('link', { name: /^Security/ }));
    const appsLink = screen.getByRole('link', { name: /App installs/ });
    expect(screen.queryByRole('link', { name: 'Console identity' })).toBeNull();
    fireEvent.click(appsLink);
    expect(appsLink.getAttribute('aria-current')).toBe('location');
    expect(document.activeElement).toBe(document.getElementById('security-apps'));

    // On a phone, the nested sub-anchor list is hidden so the horizontal line menu stays single-row.
    applyAt(390);
    expect(getComputedStyle(container.querySelector('.v2-secnav__sub')!).display).toBe('none');
  });

  it('constrains desktop sticky rail height for short viewports and resets overflow on mobile', () => {
    const desktopNavRule = /\.v2\s+\.v2-seclayout__nav\s*\{([^}]*)\}/.exec(CSS)?.[1] ?? '';
    expect(desktopNavRule).toContain('max-height: calc(100vh - var(--space-6) - var(--space-6));');
    expect(desktopNavRule).toContain('max-height: calc(100dvh - var(--space-6) - var(--space-6));');

    applyAt(1100);
    const { rail } = renderNav();
    expect(rail.overflowY).toBe('auto');
    expect(rail.overscrollBehavior).toBe('contain');

    applyAt(390);
    const mobile = renderNav();
    expect(mobile.rail.maxHeight).toBe('none');
    expect(mobile.rail.overflowY).toBe('visible');
    expect(mobile.rail.overscrollBehavior).toBe('auto');
  });

  it('clears a stale pinned child section when its children collapse and keeps aria-current valid', () => {
    const withChildren = [
      { id: 'identity', label: 'Identity' },
      {
        id: 'kiosk',
        label: 'Kiosk',
        children: [
          { id: 'kiosk-buttons', label: 'Buttons & screens' },
          { id: 'kiosk-look', label: 'Launcher look' },
        ],
      },
      { id: 'security', label: 'Security' },
    ];
    const collapsed = [
      { id: 'identity', label: 'Identity' },
      { id: 'kiosk', label: 'Kiosk' },
      { id: 'security', label: 'Security' },
    ];

    const { rerender } = render(
      <MemoryRouter>
        <div className="v2" style={TOKENS}>
          <SectionLayout nav={<SectionNav items={withChildren} aria-label="Sections" />}>
            <section id="identity" />
            <section id="kiosk">
              <div id="kiosk-buttons" />
              <div id="kiosk-look" />
            </section>
            <section id="security" />
          </SectionLayout>
        </div>
      </MemoryRouter>,
    );

    // Pin the Kiosk section, then pin its child band #kiosk-buttons.
    fireEvent.click(screen.getByRole('link', { name: 'Kiosk' }));
    const buttonsSub = screen.getByRole('link', { name: 'Buttons & screens' });
    fireEvent.click(buttonsSub);
    expect(buttonsSub.getAttribute('aria-current')).toBe('location');

    // Collapse Kiosk (children removed): stale child pin falls back to parent Kiosk rather than losing aria-current.
    rerender(
      <MemoryRouter>
        <div className="v2" style={TOKENS}>
          <SectionLayout nav={<SectionNav items={collapsed} aria-label="Sections" />}>
            <section id="identity" />
            <section id="kiosk" />
            <section id="security" />
          </SectionLayout>
        </div>
      </MemoryRouter>,
    );

    expect(screen.queryByRole('link', { name: 'Buttons & screens' })).toBeNull();
    expect(screen.getByRole('link', { name: 'Kiosk' }).getAttribute('aria-current')).toBe('location');

    // If the entire pinned section disappears, fall back to a valid remaining section.
    const withoutKiosk = [
      { id: 'identity', label: 'Identity' },
      { id: 'security', label: 'Security' },
    ];
    rerender(
      <MemoryRouter>
        <div className="v2" style={TOKENS}>
          <SectionLayout nav={<SectionNav items={withoutKiosk} aria-label="Sections" />}>
            <section id="identity" />
            <section id="security" />
          </SectionLayout>
        </div>
      </MemoryRouter>,
    );

    const currentLinks = document.querySelectorAll('.v2-secnav [aria-current="location"]');
    expect(currentLinks.length).toBe(1);
    expect(['#identity', '#security']).toContain(currentLinks[0].getAttribute('href'));
  });

  it('keeps forced-colors active link and sublink markers separate from keyboard focus outlines', () => {
    const forcedBlock = /@media\s*\(forced-colors:\s*active\)\s*\{([\s\S]*?)\n\}/.exec(CSS)?.[1] ?? '';
    expect(forcedBlock).toBeTruthy();

    const activeTopRule =
      /\.v2\s+\.v2-secnav__item\.is-current,\s*\.v2\s+\.v2-secnav\[data-indicator\]\s+\.v2-secnav__item\.is-current\s*\{([^}]*)\}/.exec(
        forcedBlock,
      )?.[1] ?? '';
    const activeSubRule = /\.v2\s+\.v2-secnav__subitem\.is-active\s*\{([^}]*)\}/.exec(forcedBlock)?.[1] ?? '';
    const focusRule =
      /\.v2\s+\.v2-secnav__item:focus-visible,\s*\.v2\s+\.v2-secnav__subitem:focus-visible\s*\{([^}]*)\}/.exec(
        forcedBlock,
      )?.[1] ?? '';

    expect(activeTopRule).toContain('border-left-color: Highlight');
    expect(activeTopRule).not.toContain('outline:');
    expect(activeSubRule).toContain('border-left-color: Highlight');
    expect(activeSubRule).not.toContain('outline:');
    expect(focusRule).toContain('outline: var(--indicator) solid Highlight');
    expect(focusRule).toContain('outline-offset: calc(-1 * var(--indicator))');
    expect(CSS).toContain('scroll-margin-block: var(--space-1);');
  });

  const hashItems = (withChildren: boolean) => [
    { id: 'identity', label: 'Identity' },
    {
      id: 'kiosk',
      label: 'Kiosk',
      children: withChildren ? [{ id: 'kiosk-look', label: 'Launcher look' }] : undefined,
    },
    { id: 'security', label: 'Security' },
  ];
  const hashPage = (hash: string, withChildren: boolean) => (
    <MemoryRouter initialEntries={[`/${hash}`]}>
      <SectionNav items={hashItems(withChildren)} aria-label="Sections" />
      <section id="identity" />
      <section id="kiosk">{withChildren ? <div id="kiosk-look" /> : null}</section>
      {/* jsdom rects are all zero, so the scroll-spy always picks this last section: only a pin selects another. */}
      <section id="security" />
    </MemoryRouter>
  );
  const current = (name: string) => screen.getByRole('link', { name }).getAttribute('aria-current');

  it('does not re-apply the page’s opening hash when new child links appear after a click', () => {
    const { rerender } = render(hashPage('#identity', false));
    expect(current('Identity')).toBe('location');
    fireEvent.click(screen.getByRole('link', { name: 'Kiosk' }));
    rerender(hashPage('#identity', true));
    expect(current('Kiosk')).toBe('location');
    expect(current('Identity')).toBeNull();
  });

  it('resolves an opening hash whose target mounts later', () => {
    const { rerender } = render(hashPage('#kiosk-look', false));
    expect(current('Security')).toBe('location');
    rerender(hashPage('#kiosk-look', true));
    expect(current('Kiosk')).toBe('location');
    expect(current('Launcher look')).toBe('location');
  });
});
