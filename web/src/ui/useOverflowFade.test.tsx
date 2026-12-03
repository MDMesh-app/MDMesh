// A strip that scrolls sideways (phones) keeps its current item in view and clear of the edge fades: on first
// render, when the selection changes, and after a render that moved it, but a strip scrolled by hand stays put.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from '../test/render';
import { Segmented } from './Segmented';
import { Tabs } from './Tabs';

const OPTIONS = [
  { value: 'a', label: 'Always-on' },
  { value: 'b', label: 'Battery-saver' },
  { value: 'c', label: 'Off' },
];
const TRACK_W = 200;

let scrollTo: ReturnType<typeof vi.fn>;
let scrollLeft = 0;
/** The items' widths, side by side, and the strip's inline padding: a test changes them to move the layout. */
let widths: number[] = [];
let pad = 0;
const jsdomScrollTo = HTMLElement.prototype.scrollTo;

beforeEach(() => {
  // jsdom has no layout: a 200px strip holding items of `widths`, side by side, inside `pad` on each side.
  widths = [150, 150, 150];
  pad = 0;
  scrollLeft = 0;
  const isStrip = (el: Element) => el.classList.contains('v2-seg') || el.classList.contains('v2-tabs');
  const index = (el: Element) => Array.from(el.parentElement?.children ?? []).indexOf(el);
  const sum = (n: number) => widths.slice(0, n).reduce((a, b) => a + b, 0);
  vi.spyOn(HTMLElement.prototype, 'scrollWidth', 'get').mockImplementation(function (this: HTMLElement) {
    return isStrip(this) ? sum(widths.length) + 2 * pad : 0;
  });
  vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockImplementation(function (this: HTMLElement) {
    return isStrip(this) ? TRACK_W : 0;
  });
  vi.spyOn(HTMLElement.prototype, 'offsetWidth', 'get').mockImplementation(function (this: HTMLElement) {
    return isStrip(this) ? TRACK_W : (widths[index(this)] ?? 0);
  });
  vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (this: Element) {
    const left = isStrip(this) ? 0 : pad + sum(index(this)) - scrollLeft;
    const width = isStrip(this) ? TRACK_W : (widths[index(this)] ?? 0);
    return { left, right: left + width, top: 0, bottom: 0, width, height: 0, x: left, y: 0, toJSON: () => ({}) };
  });
  vi.spyOn(HTMLElement.prototype, 'scrollLeft', 'get').mockImplementation(function (this: HTMLElement) {
    return isStrip(this) ? scrollLeft : 0;
  });
  scrollTo = vi.fn(({ left }: { left: number }) => {
    scrollLeft = left;
  });
  HTMLElement.prototype.scrollTo = scrollTo as unknown as HTMLElement['scrollTo'];
});

afterEach(() => {
  vi.restoreAllMocks();
  HTMLElement.prototype.scrollTo = jsdomScrollTo;
});

const view = (value: string) => <Segmented options={OPTIONS} value={value} onChange={() => undefined} aria-label="Connection" />;

describe('useKeepCurrentInView', () => {
  it('scrolls a selected option past the edge into view', () => {
    render(view('c'));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    // As far as the track goes: the last option, whole, at its end.
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 450 - TRACK_W });
  });

  it('scrolls a padded track all the way, so no fade is left over the last option', () => {
    pad = 3;
    render(view('c'));
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 456 - TRACK_W });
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

  it('follows the selection when a later render moves it (a count arriving before it)', () => {
    widths = [150, 100, 150];
    const { rerender } = render(view('b'));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    widths = [250, 100, 150];
    rerender(view('b'));
    expect(scrollTo).toHaveBeenCalledTimes(2);
    // The option, now at 250-350, whole and clear of both 32px fades.
    const left = scrollTo.mock.calls[1][0].left as number;
    expect(250 - left).toBeGreaterThanOrEqual(32);
    expect(350 - left).toBeLessThanOrEqual(TRACK_W - 32);
  });

  it('leaves a track scrolled by hand until the selection changes', () => {
    const { rerender } = render(view('c'));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    scrollLeft = 0;
    widths = [250, 150, 150];
    rerender(view('c'));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    rerender(view('b'));
    expect(scrollTo).toHaveBeenCalledTimes(2);
  });

  it('scrolls a tab row to a selected tab past the edge (a device page opened on a later tab)', () => {
    widths = [90, 90, 90, 90];
    const items = ['overview', 'control', 'activity', 'location'].map((key) => ({ key, label: key }));
    render(<Tabs items={items} value="location" onChange={() => undefined} aria-label="Device" />);
    expect(scrollTo).toHaveBeenCalledTimes(1);
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 360 - TRACK_W });
  });
});
