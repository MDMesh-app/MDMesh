// A segmented control whose track scrolls sideways (phones) keeps its selected option in view: on first render, when
// the selection changes, and after a render that moved it, but a track scrolled by hand stays where it was put.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from '../test/render';
import { Segmented } from './Segmented';

const OPTIONS = [
  { value: 'a', label: 'Always-on' },
  { value: 'b', label: 'Battery-saver' },
  { value: 'c', label: 'Off' },
];
const OPTION_W = 150;
const TRACK_W = 200;

let scrollTo: ReturnType<typeof vi.fn>;
let scrollLeft = 0;
const jsdomScrollTo = HTMLElement.prototype.scrollTo;

beforeEach(() => {
  // jsdom has no layout: a 200px track holding three 150px options, side by side.
  const isTrack = (el: Element) => el.classList.contains('v2-seg');
  vi.spyOn(HTMLElement.prototype, 'scrollWidth', 'get').mockImplementation(function (this: HTMLElement) {
    return isTrack(this) ? OPTION_W * OPTIONS.length : 0;
  });
  vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockImplementation(function (this: HTMLElement) {
    return isTrack(this) ? TRACK_W : 0;
  });
  vi.spyOn(HTMLElement.prototype, 'offsetWidth', 'get').mockReturnValue(OPTION_W);
  vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (this: Element) {
    const i = Array.from(this.parentElement?.children ?? []).indexOf(this);
    const left = isTrack(this) ? 0 : i * OPTION_W - scrollLeft;
    return { left, right: left + OPTION_W, top: 0, bottom: 0, width: OPTION_W, height: 0, x: left, y: 0, toJSON: () => ({}) };
  });
  scrollLeft = 0;
  vi.spyOn(HTMLElement.prototype, 'scrollLeft', 'get').mockImplementation(function (this: HTMLElement) {
    return isTrack(this) ? scrollLeft : 0;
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
    expect(scrollTo.mock.calls[0][0]).toEqual({ left: 300 + OPTION_W - TRACK_W });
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

  it('leaves a track scrolled by hand until the selection changes', () => {
    const { rerender } = render(view('c'));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    scrollLeft = 0;
    rerender(view('c'));
    expect(scrollTo).toHaveBeenCalledTimes(1);
    rerender(view('b'));
    expect(scrollTo).toHaveBeenCalledTimes(2);
  });
});
