// A segmented control too narrow for its options is a dropdown with the same name, description, value and choices,
// in a box of the same size; it turns back once the box is as wide as the options need.
import { act, fireEvent, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from '../test/render';
import { chooseOption } from '../test/select';
import { Segmented, TriState } from './Segmented';

/**
 * The width the control's box gets, and its options' own widths (jsdom has no layout). `liveExtra` widens the live
 * options (buttons) beyond the unseen measuring copy's (spans), as a rounding the copy doesn't share would.
 */
let boxW = 400;
let optW = 100;
let liveExtra = 0;
let observers: Array<() => void> = [];
const resize = () => act(() => observers.forEach((cb) => cb()));

beforeEach(() => {
  boxW = 400;
  optW = 100;
  liveExtra = 0;
  observers = [];
  vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (this: Element) {
    // A track is drawn at its inline width, else at its options' (a row's own width), capped by what it gets.
    const opt = (el: Element) => optW + (el.tagName === 'BUTTON' ? liveExtra : 0);
    const own = () => Array.from(this.children).filter((c) => c.classList.contains('v2-seg__opt')).reduce((w, c) => w + opt(c), 0);
    const width = this.classList.contains('v2-seg')
      ? Math.min(boxW, parseFloat((this as HTMLElement).style?.width ?? '') || own())
      : this.classList.contains('v2-seg__opt')
        ? opt(this)
        : 0;
    return { left: 0, right: width, top: 0, bottom: 0, width, height: 0, x: 0, y: 0, toJSON: () => ({}) };
  });
  vi.stubGlobal(
    'ResizeObserver',
    class {
      constructor(cb: () => void) {
        observers.push(cb);
      }
      observe() {}
      unobserve() {}
      disconnect() {}
    },
  );
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

const OPTIONS = [
  { value: 'DONOTTRACK', label: 'Do not track' },
  { value: 'WIFI', label: 'Last known (passive)' },
  { value: 'GPS', label: 'GPS (fresh fix)', count: 3 },
];

describe('Segmented that does not fit', () => {
  it('stays a segmented control while its options fit', () => {
    render(<Segmented options={OPTIONS} value="WIFI" onChange={() => undefined} aria-label="Location reporting" />);
    expect(screen.getByRole('radiogroup', { name: 'Location reporting' })).toBeTruthy();
    expect(screen.queryByRole('combobox')).toBeNull();
  });

  it('is a dropdown with the same name, description and value when they don’t, and reports the option’s value', () => {
    boxW = 250;
    const onChange = vi.fn();
    render(
      <>
        <p id="loc-help">How the device reports where it is.</p>
        <Segmented
          options={OPTIONS}
          value="WIFI"
          onChange={onChange}
          aria-label="Location reporting"
          aria-describedby="loc-help"
        />
      </>,
    );
    expect(screen.queryByRole('radiogroup')).toBeNull();
    const select = screen.getByRole('combobox', { name: 'Location reporting' });
    expect(select.getAttribute('aria-describedby')).toContain('loc-help');
    expect(select.textContent).toContain('Last known (passive)');
    // The same box: the width the options need (3 × 100), capped by the 250 it gets.
    expect((select.parentElement as HTMLElement).style.width).toBe('300px');
    chooseOption(select, /GPS \(fresh fix\)\s*3/);
    expect(onChange).toHaveBeenCalledWith('GPS');
  });

  it('keeps a policy’s own values (Not managed is null) and stays disabled when the control is', () => {
    boxW = 200;
    const onChange = vi.fn();
    const { rerender } = render(<TriState value={false} onChange={onChange} aria-label="Camera" />);
    const select = screen.getByRole('combobox', { name: 'Camera' });
    expect(select.textContent).toContain('Block');
    chooseOption(select, 'Not managed');
    expect(onChange).toHaveBeenCalledWith(null);
    rerender(<TriState value={false} onChange={onChange} aria-label="Camera" disabled />);
    expect((screen.getByRole('combobox', { name: 'Camera' }) as HTMLButtonElement).disabled).toBe(true);
  });

  it('turns into a dropdown when its row narrows, and back once the box is as wide as the options need', () => {
    render(<Segmented options={OPTIONS} value="GPS" onChange={() => undefined} aria-label="Location reporting" />);
    expect(screen.getByRole('radiogroup')).toBeTruthy();
    boxW = 299;
    resize();
    expect(screen.getByRole('combobox', { name: 'Location reporting' })).toBeTruthy();
    // Wider, but not yet wide enough: it stays a dropdown, so it never flips back and forth.
    boxW = 299.4;
    resize();
    expect(screen.getByRole('combobox')).toBeTruthy();
    boxW = 300;
    resize();
    expect(screen.getByRole('radio', { name: 'GPS (fresh fix) 3', checked: true })).toBeTruthy();
    expect(screen.queryByRole('combobox')).toBeNull();
  });

  it('re-measures as a dropdown: it turns back once the options fit, as after a font loads, and its box follows them', () => {
    boxW = 280;
    render(<Segmented options={OPTIONS} value="GPS" onChange={() => undefined} aria-label="Location reporting" />);
    const select = screen.getByRole('combobox', { name: 'Location reporting' });
    expect((select.parentElement as HTMLElement).style.width).toBe('300px');
    // The options grow (a wider count, a font): still a dropdown, now as wide as they need.
    optW = 110;
    resize();
    expect((screen.getByRole('combobox').parentElement as HTMLElement).style.width).toBe('330px');
    // They shrink to 270 in the 280 the box gets: a row again.
    optW = 90;
    resize();
    expect(screen.getByRole('radio', { name: 'GPS (fresh fix) 3', checked: true })).toBeTruthy();
  });

  it('settles when the live row and its unseen copy differ by a pixel', () => {
    // The live options are 1px wider in all (301) than the copy (300), and the box gets 300.2, between the two.
    // Measuring the live row as a row (301: too wide) and the copy as a dropdown (300: fits) flipped forever (#185).
    liveExtra = 1 / 3;
    boxW = 300.2;
    const errors = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    render(<Segmented options={OPTIONS} value="GPS" onChange={() => undefined} aria-label="Location reporting" />);
    expect(screen.getByRole('radiogroup', { name: 'Location reporting' })).toBeTruthy();
    resize();
    resize();
    expect(screen.getByRole('radiogroup', { name: 'Location reporting' })).toBeTruthy();
    expect(errors).not.toHaveBeenCalled();
  });

  it('holds its form in the half-pixel between going and coming back', () => {
    render(<Segmented options={OPTIONS} value="GPS" onChange={() => undefined} aria-label="Location reporting" />);
    // Short of the 300 it needs by less than half a pixel: rounding, still a row.
    boxW = 299.6;
    resize();
    expect(screen.getByRole('radiogroup')).toBeTruthy();
    boxW = 299.4;
    resize();
    expect(screen.getByRole('combobox')).toBeTruthy();
    // Back to 299.6: not yet the whole 300, so still a dropdown.
    boxW = 299.6;
    resize();
    expect(screen.getByRole('combobox')).toBeTruthy();
    boxW = 300;
    resize();
    expect(screen.getByRole('radiogroup')).toBeTruthy();
  });

  it('names an option by its ariaLabel in the dropdown too', () => {
    boxW = 100;
    const options = [
      { value: 'table', label: <svg />, ariaLabel: 'Table' },
      { value: 'cards', label: <svg />, ariaLabel: 'Cards' },
    ];
    render(<Segmented options={options} value="table" onChange={() => undefined} aria-label="View" />);
    const select = screen.getByRole('combobox', { name: 'View' });
    expect(select.textContent).toBe('Table');
    fireEvent.click(select);
    expect(screen.getByRole('option', { name: 'Cards' })).toBeTruthy();
  });
});
