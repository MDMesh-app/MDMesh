import { act } from '@testing-library/react';
import { vi } from 'vitest';

/**
 * jsdom has no layout: every box is `width` wide (a phone's card, or a window with the sidebar), and a table needs
 * `need(wrap)` (600 unless given; it can count the table's columns), so it scrolls sideways where the box is narrower.
 * `resize` changes the width and calls the observers back, as a resize would.
 */
export function narrowBox(width: number, need: (wrap: HTMLElement) => number = () => 600) {
  const observers: Array<() => void> = [];
  vi.stubGlobal(
    'ResizeObserver',
    class {
      constructor(private cb: () => void) {}
      observe() {
        observers.push(this.cb);
      }
      unobserve() {}
      disconnect() {}
    },
  );
  vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockImplementation(() => width);
  vi.spyOn(HTMLElement.prototype, 'scrollWidth', 'get').mockImplementation(function (this: HTMLElement) {
    return this.classList.contains('v2-tablewrap') ? Math.max(need(this), width) : width;
  });
  return (next: number) => {
    width = next;
    act(() => observers.forEach((cb) => cb()));
  };
}
