// A switcher whose list gets shorter below it doesn't pull the page up: the page keeps the height that holds the
// switcher where it was on screen, and gives it back as the user scrolls up (ui/keepInPlace).
import { act, fireEvent, screen } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from '../test/render';
import { releaseFloor } from './keepInPlace';
import { Pagination } from './Pagination';
import { Segmented } from './Segmented';

/**
 * jsdom has no layout, so this is a page's: 100 px above the switcher, 100 px per row below it, a 900 px window. The
 * page is as tall as its content or the shell's floor, and the browser keeps the scroll inside it (the clamp).
 */
const VIEW = 900;
const SWITCHER = 100;
let y = 0;
let frames = new Map<number, FrameRequestCallback>();
let nextFrame = 0;

const shell = () => document.querySelector<HTMLElement>('.v2-shell')!;
const floor = () => parseFloat(shell().style.getPropertyValue('--shell-floor')) || 0;
const lift = () => parseFloat(document.querySelector<HTMLElement>('.v2-pager')?.style.marginTop ?? '') || 0;
const pageHeight = () => Math.max(VIEW, SWITCHER + 100 + document.querySelectorAll('li').length * 100 + lift(), floor());
/** Where the pager is on screen: under the rows, plus any space kept above it. */
const pagerTop = () => SWITCHER + document.querySelectorAll('li').length * 100 + lift() - scrollY();
const scrollY = () => Math.min(y, pageHeight() - VIEW);
const switcherTop = () => SWITCHER - scrollY();
/** One frame: what keepInPlace does before it paints. */
const frame = () =>
  act(() => {
    const run = [...frames.values()];
    frames = new Map();
    run.forEach((cb) => cb(performance.now()));
  });
const scrollTo = (to: number) => {
  y = to;
  y = scrollY();
  fireEvent.scroll(window);
};

function Page() {
  const [rows, setRows] = useState(8);
  return (
    <div className="v2-shell">
      <main id="v2-main">
        <Segmented
          aria-label="Filter activity"
          options={[
            { value: 8, label: 'All' },
            { value: 1, label: 'Commands' },
          ]}
          value={rows}
          onChange={setRows}
        />
        <ol>
          {Array.from({ length: rows }, (_, i) => (
            <li key={i}>Row {i}</li>
          ))}
        </ol>
      </main>
    </div>
  );
}

/** 25 rows, 10 a page, the pager under them. */
function Paged() {
  const [page, setPage] = useState(1);
  return (
    <div className="v2-shell">
      <main id="v2-main">
        <ol>
          {Array.from({ length: Math.min(10, 25 - (page - 1) * 10) }, (_, i) => (
            <li key={i}>Row {i}</li>
          ))}
        </ol>
        <Pagination page={page} pageSize={10} total={25} onPageChange={setPage} noun="rows" />
      </main>
    </div>
  );
}

beforeEach(() => {
  y = 0;
  frames = new Map();
  vi.spyOn(window, 'innerHeight', 'get').mockReturnValue(VIEW);
  vi.spyOn(window, 'scrollY', 'get').mockImplementation(scrollY);
  vi.spyOn(document.documentElement, 'scrollHeight', 'get').mockImplementation(pageHeight);
  vi.spyOn(window, 'scrollTo').mockImplementation(((_x: number, to: number) => scrollTo(to)) as typeof window.scrollTo);
  vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (this: Element) {
    const top = this.classList.contains('v2-seg') ? switcherTop() : this.closest('.v2-pager') ? pagerTop() : 0;
    return { left: 0, right: 0, top, bottom: top, width: 0, height: 0, x: 0, y: top, toJSON: () => ({}) };
  });
  vi.stubGlobal('requestAnimationFrame', (cb: FrameRequestCallback) => {
    frames.set(++nextFrame, cb);
    return nextFrame;
  });
  vi.stubGlobal('cancelAnimationFrame', (id: number) => frames.delete(id));
});

afterEach(() => {
  releaseFloor();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe('keepInPlace', () => {
  it('keeps a pressed switcher where it was when the list below it gets shorter', () => {
    render(<Page />);
    scrollTo(1000); // the end: a 1000 px page in a 900 px window
    expect(scrollY()).toBe(100);
    expect(switcherTop()).toBe(0);

    fireEvent.click(screen.getByRole('radio', { name: 'Commands' }));
    // One row is a 300 px page: the browser pulls the scroll to 0, and the switcher 100 px down the screen.
    expect(scrollY()).toBe(0);
    frame();
    expect(switcherTop()).toBe(0);
    expect(scrollY()).toBe(100);
    expect(floor()).toBe(1000);

    // Scrolling back up gives the height back; once the page fits the window it is its own height again.
    scrollTo(40);
    expect(floor()).toBe(940);
    scrollTo(0);
    expect(floor()).toBe(0);
  });

  it('lets go once the user scrolls', () => {
    render(<Page />);
    scrollTo(1000);
    fireEvent.click(screen.getByRole('radio', { name: 'Commands' }));
    fireEvent.wheel(window);
    frame();
    expect(scrollY()).toBe(0);
    expect(floor()).toBe(0);
  });

  it('keeps a pager in place over a short last page at the top of the page', () => {
    render(<Paged />);
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    frame();
    const at = pagerTop();
    expect(at).toBe(1100);
    scrollTo(300);
    expect(pagerTop()).toBe(800);

    // Page 3 has 5 rows: 500 px less above the pager, and only 300 px of scroll to give back.
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    frame();
    expect(pagerTop()).toBe(800);
    expect(scrollY()).toBe(0);
    expect(lift()).toBe(200);

    // Back to a full page: the space goes.
    fireEvent.click(screen.getByRole('button', { name: 'Previous' }));
    frame();
    expect(pagerTop()).toBe(800);
    expect(lift()).toBe(0);
  });
});
