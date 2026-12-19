// A switcher whose list gets shorter below it doesn't pull the page up: at the press the page takes the bottom of the
// view as its least height, and gives it back as the user scrolls up (ui/keepInPlace).
import { fireEvent, screen } from '@testing-library/react';
import { useState } from 'react';
import { MemoryRouter, Route, Routes, useNavigate } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from '../test/render';
import { chooseOption } from '../test/select';
import { releaseFloor, useFloorPerPage } from './keepInPlace';
import { Pagination } from './Pagination';
import { Segmented } from './Segmented';

/**
 * jsdom has no layout, so this is a page's: 100 px above the switcher, 100 px per row below it, a 900 px window. The
 * page is as tall as its content or the shell's floor, and the browser keeps the scroll inside it (the clamp).
 */
const VIEW = 900;
const SWITCHER = 100;
let y = 0;

const shell = () => document.querySelector<HTMLElement>('.v2-shell')!;
const floor = () => parseFloat(shell().style.getPropertyValue('--shell-floor')) || 0;
const pageHeight = () => Math.max(VIEW, SWITCHER + 100 + document.querySelectorAll('li').length * 100, floor());
const scrollY = () => Math.min(y, pageHeight() - VIEW);
const switcherTop = () => SWITCHER - scrollY();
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
        <Moves />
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

/** The shell's part: the hook, and a link-free way to change page. */
function Moves() {
  useFloorPerPage();
  const navigate = useNavigate();
  return (
    <button type="button" onClick={() => void navigate('/next')}>
      Next page
    </button>
  );
}

const inRouter = () => (
  <MemoryRouter initialEntries={['/']}>
    <Routes>
      <Route path="*" element={<Page />} />
    </Routes>
  </MemoryRouter>
);

beforeEach(() => {
  y = 0;
  vi.spyOn(window, 'innerHeight', 'get').mockReturnValue(VIEW);
  vi.spyOn(window, 'scrollY', 'get').mockImplementation(scrollY);
});

afterEach(() => {
  releaseFloor();
  vi.restoreAllMocks();
});

describe('keepInPlace', () => {
  it('keeps a pressed switcher where it was when the list below it gets shorter', () => {
    render(inRouter());
    scrollTo(1000); // the end: a 1000 px page in a 900 px window
    expect(scrollY()).toBe(100);
    expect(switcherTop()).toBe(0);

    // One row is a 300 px page; the floor keeps it 1000 px, so the browser has nothing to pull up.
    fireEvent.click(screen.getByRole('radio', { name: 'Commands' }));
    expect(floor()).toBe(1000);
    expect(scrollY()).toBe(100);
    expect(switcherTop()).toBe(0);

    // Scrolling back up gives the height back; once the page fits the window it is its own height again.
    scrollTo(40);
    expect(floor()).toBe(940);
    scrollTo(0);
    expect(floor()).toBe(0);
  });

  it('lets the next page be its own height', () => {
    const add = vi.spyOn(window, 'addEventListener');
    const remove = vi.spyOn(window, 'removeEventListener');
    render(inRouter());
    scrollTo(1000);
    fireEvent.click(screen.getByRole('radio', { name: 'Commands' }));
    expect(floor()).toBe(1000);
    const listener = add.mock.calls.find(([t]) => t === 'scroll')?.[1];

    fireEvent.click(screen.getByRole('button', { name: 'Next page' }));
    expect(floor()).toBe(0);
    expect(remove).toHaveBeenCalledWith('scroll', listener);
  });

  it('gives a pager under its list no floor', () => {
    function Paged() {
      const [size, setSize] = useState(10);
      return (
        <div className="v2-shell">
          <main id="v2-main">
            <ol>
              {Array.from({ length: size }, (_, i) => (
                <li key={i}>Row {i}</li>
              ))}
            </ol>
            <Pagination page={1} pageSize={size} total={60} onPageChange={() => {}} pageSizeOptions={[10, 50]} onPageSizeChange={setSize} />
          </main>
        </div>
      );
    }
    render(<Paged />);
    chooseOption(screen.getByRole('combobox', { name: 'Rows per page' }), '50');
    scrollTo(5000);
    expect(scrollY()).toBe(4300);
    chooseOption(screen.getByRole('combobox', { name: 'Rows per page' }), '10');
    expect(floor()).toBe(0);
  });
});
