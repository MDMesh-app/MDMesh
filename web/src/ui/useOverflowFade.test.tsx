// A strip that scrolls sideways (phones) keeps its current item in view and clear of the edge fades: on first
// render, when the selection changes, after a render that moved it and when it is resized, but a strip scrolled by
// hand stays put.
import { act, fireEvent, screen } from '@testing-library/react';
import { useLayoutEffect } from 'react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from '../test/render';
import { SectionNav } from './SectionNav';
import { LinkTabs, Tabs } from './Tabs';

const OPTIONS = [
  { value: 'a', label: 'Always-on' },
  { value: 'b', label: 'Battery-saver' },
  { value: 'c', label: 'Off' },
];
/** The strip's width, and the edge fades' (`--space-8`). */
let trackW = 200;
const FADE = 32;

let scrollTo: ReturnType<typeof vi.fn>;
let scrollLeft = 0;
/** The items' widths, side by side, and the strip's inline padding: a test changes them to move the layout. */
let widths: number[] = [];
let pad = 0;
/** The strip's border width: the items start inside it. */
let border = 0;
/** What each item's icon adds to its width: a tab row drops its icons (`is-compact`) when it doesn't fit. */
let iconW = 0;
const jsdomScrollTo = HTMLElement.prototype.scrollTo;
const jsdomStyle = window.getComputedStyle.bind(window);
/** The ResizeObservers, and what each observes: a test calls them back as a resize would. */
let observers: Array<{ cb: () => void; observed: Set<Element> }> = [];
/** A resize of `el` (without it, of everything observed): the observers watching it are called back. */
const resize = (el?: Element) =>
  act(() => observers.filter((o) => (el ? o.observed.has(el) : o.observed.size)).forEach((o) => o.cb()));

beforeEach(() => {
  // jsdom has no layout: a 200px strip holding items of `widths`, side by side, inside `pad` on each side.
  widths = [150, 150, 150];
  pad = 0;
  border = 0;
  iconW = 0;
  scrollLeft = 0;
  trackW = 200;
  observers = [];
  const isStrip = (el: Element) => ['v2-seg', 'v2-tabs', 'v2-secnav'].some((c) => el.classList.contains(c));
  const index = (el: Element) => Array.from(el.parentElement?.children ?? []).indexOf(el);
  const sum = (n: number) => widths.slice(0, n).reduce((a, b) => a + b, 0);
  vi.spyOn(HTMLElement.prototype, 'scrollWidth', 'get').mockImplementation(function (this: HTMLElement) {
    if (!isStrip(this)) return 0;
    return sum(widths.length) + 2 * pad - (this.classList.contains('is-compact') ? iconW * widths.length : 0);
  });
  vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockImplementation(function (this: HTMLElement) {
    return isStrip(this) ? trackW : 0;
  });
  vi.spyOn(HTMLElement.prototype, 'offsetWidth', 'get').mockImplementation(function (this: HTMLElement) {
    return isStrip(this) ? trackW : (widths[index(this)] ?? 0);
  });
  vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (this: Element) {
    const left = isStrip(this) ? 0 : border + pad + sum(index(this)) - scrollLeft;
    const width = isStrip(this) ? trackW : (widths[index(this)] ?? 0);
    return { left, right: left + width, top: 0, bottom: 0, width, height: 0, x: left, y: 0, toJSON: () => ({}) };
  });
  vi.spyOn(Element.prototype, 'clientLeft', 'get').mockImplementation(function (this: Element) {
    return isStrip(this) ? border : 0;
  });
  vi.spyOn(HTMLElement.prototype, 'scrollLeft', 'get').mockImplementation(function (this: HTMLElement) {
    return isStrip(this) ? scrollLeft : 0;
  });
  scrollTo = vi.fn(({ left }: { left: number }) => {
    scrollLeft = left;
  });
  HTMLElement.prototype.scrollTo = scrollTo as unknown as HTMLElement['scrollTo'];
  // No stylesheet in jsdom: the fade width the strip reads from the design tokens.
  vi.spyOn(window, 'getComputedStyle').mockImplementation((el, pseudo) => {
    const style = jsdomStyle(el, pseudo);
    const read = style.getPropertyValue.bind(style);
    style.getPropertyValue = (name: string) => (name === '--space-8' ? `${FADE}px` : read(name));
    return style;
  });
  vi.stubGlobal(
    'ResizeObserver',
    class {
      readonly observed = new Set<Element>();
      constructor(readonly cb: () => void) {
        observers.push(this);
      }
      observe(el: Element) {
        this.observed.add(el);
      }
      unobserve(el: Element) {
        this.observed.delete(el);
      }
      disconnect() {
        this.observed.clear();
      }
    },
  );
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  HTMLElement.prototype.scrollTo = jsdomScrollTo;
});

// A row of tabs: a segmented control too narrow for its options is a dropdown instead (Segmented.test.tsx).
const view = (value: string, options = OPTIONS) => (
  <Tabs
    items={options.map((o) => ({ key: o.value, label: o.label }))}
    value={value}
    onChange={() => undefined}
    aria-label="Connection"
  />
);
/** A one-finger swipe over `el` from (x, y) by (dx, dy). */
const swipe = (el: HTMLElement, [x, y]: [number, number], dx: number, dy: number) => {
  fireEvent.touchStart(el, { touches: [{ clientX: x, clientY: y }] });
  fireEvent.touchMove(el, { touches: [{ clientX: x + dx, clientY: y + dy }] });
};

describe('useOverflowFade', () => {
  const nav = (counts: boolean) => (
    <MemoryRouter>
      <SectionNav
        items={['account', 'server', 'updates'].map((id) => ({ id, label: id, meta: counts && id === 'updates' ? '1 ready' : undefined }))}
        activeId="account"
        aria-label="Sections"
      />
    </MemoryRouter>
  );
  const strip = () => screen.getByRole('navigation', { name: 'Sections' });

  it('fades the end when a later render widens an item past it (a count arriving), though the strip keeps its size', () => {
    widths = [60, 60, 60];
    const { rerender } = render(nav(false));
    expect(strip().dataset.overflow).toBeUndefined();
    widths = [60, 60, 120];
    rerender(nav(true));
    expect(strip().dataset.overflow).toBe('end');
  });

  it('fades the end when an item widens with no render (a font loading)', () => {
    widths = [60, 60, 60];
    render(nav(false));
    expect(strip().dataset.overflow).toBeUndefined();
    widths = [60, 60, 120];
    resize(strip().lastElementChild!);
    expect(strip().dataset.overflow).toBe('end');
  });
});

describe('useKeepCurrentInView', () => {
  it('scrolls a selected option past the edge into view', () => {
    render(view('c'));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    // As far as the track goes: the last option, whole, at its end.
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 450 - trackW });
  });

  it('scrolls a padded track all the way, so no fade is left over the last option', () => {
    pad = 3;
    render(view('c'));
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 456 - trackW });
  });

  it('leaves a selected option that is already in view', () => {
    render(view('a'));
    expect(scrollTo).not.toHaveBeenCalled();
  });

  it('scrolls again only when the selection changes', () => {
    const { rerender } = render(view('b'));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    rerender(view('b'));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    rerender(view('c'));
    expect(scrollTo).toHaveBeenCalledTimes(2);
  });

  it('places the selection in the commit of a render that makes the track overflow, before the page can paint', () => {
    trackW = 500;
    let placedAtLayout = -1;
    // A parent's layout effect runs after its children's, in the same commit, before paint and before passive effects.
    function Page() {
      useLayoutEffect(() => {
        placedAtLayout = scrollTo.mock.calls.length;
      });
      return view('c');
    }
    const { rerender } = render(<Page />);
    expect(scrollTo).not.toHaveBeenCalled();
    trackW = 200; // a count arriving in a tab: the track now overflows
    rerender(<Page />);
    expect(placedAtLayout).toBe(1);
  });

  it('follows the selection when a later render moves it (a count arriving before it)', () => {
    widths = [150, 100, 150];
    const { rerender } = render(view('b'));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    widths = [250, 100, 150];
    rerender(view('b'));
    expect(scrollTo).toHaveBeenCalledTimes(2);
    // The option, now at 250-350, whole and clear of both fades.
    const left = scrollTo.mock.calls[1][0].left as number;
    expect(250 - left).toBeGreaterThanOrEqual(FADE);
    expect(350 - left).toBeLessThanOrEqual(trackW - FADE);
  });

  it('shows the start of an option too wide to clear both fades, at the start fade edge', () => {
    widths = [150, 190, 150];
    render(view('b'));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 150 - FADE });
  });

  it('measures the items from inside the strip border', () => {
    border = 1;
    widths = [150, 190, 150];
    render(view('b'));
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 150 - FADE });
  });

  it('scrolls by whole pixels, to the side that keeps the option clear (the browser rounds scrollLeft)', () => {
    // The option at 150.6-340.6: from 118.6 it is cut by the start fade, so 119, not 118.
    widths = [150.6, 190, 150];
    render(view('b'));
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 119 });
  });

  it('scrolls near the end when that shows more of a wide option there (no end fade)', () => {
    // Between the fades it would show 136 of its 190px; near the end, with no end fade, 159 (1px short of the end,
    // where the start fade covers 1px less).
    widths = [150, 190, 10];
    render(view('b'));
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 350 - trackW - 1 });
  });

  it('stops 1px short of the end when that shows more of a wide option (the end fade is still off there)', () => {
    // The French control choice at 340px: from 157 the option shows 150 of its 160px, from the end (158) 149.
    pad = 3;
    trackW = 184;
    widths = [176, 160];
    render(view('b'));
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 157 });
  });

  it('places the selection again when the strip is resized', () => {
    trackW = 500;
    render(view('c'));
    expect(scrollTo).not.toHaveBeenCalled();
    trackW = 200;
    resize();
    expect(scrollTo).toHaveBeenCalledTimes(1);
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 450 - trackW });
  });

  it('watches the sizes of items a later render adds (a strip that mounts empty)', () => {
    widths = [50, 50, 50];
    const { rerender } = render(view('c', []));
    rerender(view('c'));
    expect(scrollTo).not.toHaveBeenCalled();
    // A font loading widens the options; the strip keeps its size.
    widths = [150, 150, 150];
    resize(screen.getByRole('tab', { name: 'Off' }));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 450 - trackW });
  });

  it('leaves a track scrolled sideways by hand until the selection changes', () => {
    const { rerender } = render(view('c'));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    fireEvent.wheel(screen.getByRole('tablist', { name: 'Connection' }), { deltaX: 40 });
    scrollLeft = 0;
    widths = [250, 150, 150];
    rerender(view('c'));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    resize();
    expect(scrollTo).toHaveBeenCalledTimes(1);
    rerender(view('b'));
    expect(scrollTo).toHaveBeenCalledTimes(2);
  });

  // By hand, the track stays put on a resize; a vertical wheel or swipe scrolls the page, so the track is placed again.
  it.each([
    ['a vertical wheel', false, (el: HTMLElement) => fireEvent.wheel(el, { deltaY: 120 })],
    ['a sideways wheel', true, (el: HTMLElement) => fireEvent.wheel(el, { deltaX: 40 })],
    [
      'a vertical wheel with some sideways drift (a trackpad)',
      false,
      (el: HTMLElement) => fireEvent.wheel(el, { deltaX: 4, deltaY: 120 }),
    ],
    ['shift and the wheel', true, (el: HTMLElement) => fireEvent.wheel(el, { deltaY: 120, shiftKey: true })],
    // Started far right and high, and far left and low: what counts is the distance moved, not where the finger is.
    ['a vertical swipe', false, (el: HTMLElement) => swipe(el, [300, 50], 0, 60)],
    ['a sideways swipe', true, (el: HTMLElement) => swipe(el, [50, 300], 60, 10)],
  ])('%s over the track counts as scrolling it by hand: %s', (_name, byHand, scroll) => {
    trackW = 500;
    render(view('c'));
    expect(scrollTo).not.toHaveBeenCalled();
    scroll(screen.getByRole('tablist', { name: 'Connection' }));
    trackW = 200;
    resize();
    expect(scrollTo).toHaveBeenCalledTimes(byHand ? 0 : 1);
  });

  it('scrolls a tab row to a selected tab past the edge (a device page opened on a later tab)', () => {
    widths = [90, 90, 90, 90];
    const items = ['overview', 'control', 'activity', 'location'].map((key) => ({ key, label: key }));
    render(<Tabs items={items} value="location" onChange={() => undefined} aria-label="Device" />);
    expect(scrollTo).toHaveBeenCalledTimes(1);
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 360 - trackW });
  });

  it('scrolls a row of link tabs to the current one (a page opened on a later tab)', () => {
    widths = [90, 90, 90, 90];
    const items = ['overview', 'control', 'activity', 'location'].map((key) => ({ key, label: key, to: `/d/${key}` }));
    render(
      <MemoryRouter initialEntries={['/d/location']}>
        <LinkTabs items={items} aria-label="Device" />
      </MemoryRouter>,
    );
    expect(scrollTo).toHaveBeenCalledTimes(1);
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 360 - trackW });
  });

  it('scrolls a section nav to the current section', () => {
    widths = [90, 90, 90, 90];
    const items = ['general', 'apps', 'kiosk', 'network'].map((id) => ({ id, label: id }));
    render(
      <MemoryRouter>
        <SectionNav items={items} activeId="network" aria-label="Sections" />
      </MemoryRouter>,
    );
    expect(scrollTo).toHaveBeenCalledTimes(1);
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 360 - trackW });
  });
});

describe('a tab row too wide for its box', () => {
  const tabs = () => (
    <Tabs
      items={['control', 'apps', 'location'].map((key) => ({ key, label: key, icon: <svg /> }))}
      value="control"
      onChange={() => undefined}
      aria-label="Device"
    />
  );
  const row = () => screen.getByRole('tablist', { name: 'Device' });

  it('drops its icons while it doesn’t fit with them, and takes them back once it has the room', () => {
    // 3 tabs of 90 (24 of it the icon): 270 with icons, 198 without, in a 240 box (the device page's column at 1024).
    widths = [90, 90, 90];
    iconW = 24;
    trackW = 240;
    render(tabs());
    expect(row().classList.contains('is-compact')).toBe(true);
    // Wider, though still short of the 270 the icons need: no flip back and forth.
    trackW = 260;
    resize(row());
    expect(row().classList.contains('is-compact')).toBe(true);
    trackW = 270;
    resize(row());
    expect(row().classList.contains('is-compact')).toBe(false);
  });

  it('keeps its icons where it fits', () => {
    widths = [90, 90, 90];
    iconW = 24;
    trackW = 300;
    render(tabs());
    expect(row().classList.contains('is-compact')).toBe(false);
  });
});
