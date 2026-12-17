// A StackedBar with `grow` glides only when its numbers' shares change: not when the bar is resized or re-rendered
// with the same shares, and then it reads no layout at all (so gaps and rounding can't start a glide). Without `grow`
// it never reads layout.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from '../test/render';
import { StackedBar, type BarSegment } from './Bars';

/** The bar's width in px, and its left edge on the page. */
let barW = 1000;
const BAR_LEFT = 100;
/** How many times a layout read hit a bar or a segment. */
let reads = 0;

const isBar = (el: Element) => el.classList.contains('v2-stack');
const isSeg = (el: Element) => el.classList.contains('v2-stack__seg');
/** A segment's left and width in px, from the flex values: a stand-in for layout, which jsdom lacks. */
function place(seg: HTMLElement) {
  const segs = Array.from(seg.parentElement!.children) as HTMLElement[];
  const grows = segs.map((s) => parseFloat(s.style.flexGrow || s.style.flex) || 0);
  const total = grows.reduce((a, b) => a + b, 0);
  const i = segs.indexOf(seg);
  const before = grows.slice(0, i).reduce((a, b) => a + b, 0);
  return { left: (barW * before) / total, width: (barW * grows[i]) / total };
}

beforeEach(() => {
  reads = 0;
  vi.spyOn(Element.prototype, 'clientWidth', 'get').mockImplementation(function (this: Element) {
    if (isBar(this)) reads++;
    return isBar(this) ? barW : 0;
  });
  vi.spyOn(HTMLElement.prototype, 'offsetWidth', 'get').mockImplementation(function (this: HTMLElement) {
    if (isBar(this) || isSeg(this)) reads++;
    return isBar(this) ? barW : isSeg(this) ? Math.round(place(this).width) : 0;
  });
  vi.spyOn(HTMLElement.prototype, 'offsetLeft', 'get').mockImplementation(function (this: HTMLElement) {
    if (isBar(this) || isSeg(this)) reads++;
    return isBar(this) ? BAR_LEFT : isSeg(this) ? BAR_LEFT + Math.round(place(this).left) : 0;
  });
  vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (this: Element) {
    if (isBar(this) || isSeg(this)) reads++;
    const { left, width } = isSeg(this) ? place(this as HTMLElement) : { left: 0, width: isBar(this) ? barW : 0 };
    const x = BAR_LEFT + left;
    return { left: x, right: x + width, top: 0, bottom: 0, width, height: 0, x, y: 0, toJSON: () => ({}) };
  });
});
afterEach(() => {
  vi.restoreAllMocks();
  barW = 1000;
});

/** Renders the bar, and reports the glides the next render starts (the FLIP transform each segment is given). */
function bar(segments: BarSegment[], grow = true) {
  const view = render(<StackedBar segments={segments} grow={grow} />);
  const el = view.container.querySelector('.v2-stack')!;
  const seen = new MutationObserver(() => {});
  seen.observe(el, { subtree: true, attributes: true, attributeFilter: ['style'], attributeOldValue: true });
  const starts = (next: BarSegment[]) => {
    seen.takeRecords();
    view.rerender(<StackedBar segments={next} grow={grow} />);
    const out: Record<string, string> = {};
    for (const r of seen.takeRecords()) {
      const t = /transform: (translateX[^;]+)/.exec(r.oldValue ?? '');
      if (t) out[(r.target as HTMLElement).dataset.key!] = t[1];
    }
    return out;
  };
  return { starts, glides: (next: BarSegment[]) => Object.keys(starts(next)).length > 0 };
}

const HALF: BarSegment[] = [
  { value: 5, tone: 'ok' },
  { value: 5, tone: 'warn' },
];

describe('StackedBar grow', () => {
  it('glides when the shares change', () => {
    expect(bar(HALF).glides([{ value: 15, tone: 'ok' }, { value: 5, tone: 'warn' }])).toBe(true);
  });

  it('does not glide, or read layout, when the shares are unchanged, even after a resize', () => {
    const b = bar(HALF);
    reads = 0;
    expect(b.glides([...HALF])).toBe(false);
    barW = 600;
    expect(b.glides([...HALF])).toBe(false);
    // Twice the devices, the same split.
    expect(b.glides([{ value: 10, tone: 'ok' }, { value: 10, tone: 'warn' }])).toBe(false);
    expect(reads).toBe(0);
  });

  it('glides a segment in from nothing when it first appears', () => {
    expect(bar(HALF).glides([...HALF, { value: 5, tone: 'idle' }])).toBe(true);
  });

  it('starts a glide from where a running one has the segment now, so it never jumps', () => {
    const b = bar(HALF);
    // ok goes from half the bar to a quarter of it (250px), and is caught at the start of that glide: still drawn
    // 500px wide (scaleX 2 on its 250px box) when the next numbers make it three quarters (750px).
    b.starts([{ value: 1, tone: 'ok' }, { value: 3, tone: 'warn' }]);
    const real = window.getComputedStyle;
    vi.spyOn(window, 'getComputedStyle').mockImplementation((el, pseudo) => {
      const cs = real(el, pseudo);
      if ((el as HTMLElement).dataset?.key !== 'ok') return cs;
      return new Proxy(cs, { get: (t, k) => (k === 'transform' ? 'matrix(2, 0, 0, 1, 0, 0)' : Reflect.get(t, k)) });
    });
    const from = b.starts([{ value: 3, tone: 'ok' }, { value: 1, tone: 'warn' }]);
    // From 500 to 750px wide, not from the 250px box it was gliding away from.
    const [, x, scale] = /translateX\((.+)px\) scaleX\((.+)\)/.exec(from.ok)!;
    expect(Number(x)).toBe(0);
    expect(Number(scale)).toBeCloseTo(500 / 750, 5);
  });

  it('reads no layout without grow', () => {
    const b = bar(HALF, false);
    expect(b.glides([{ value: 15, tone: 'ok' }, { value: 5, tone: 'warn' }])).toBe(false);
    expect(reads).toBe(0);
  });
});
