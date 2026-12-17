import { renderHook } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { useScrollSpy } from './SectionNav';

/** Sections with these viewport tops and bottoms, in an 800px window scrolled to the end of a 2000px page. */
function page(rects: Record<string, [number, number]>) {
  document.body.innerHTML = Object.keys(rects).map((id) => `<section id="${id}"></section>`).join('');
  vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
    const [top, bottom] = rects[this.id] ?? [0, 0];
    return { top, bottom, height: bottom - top, left: 0, right: 0, width: 0, x: 0, y: top, toJSON: () => ({}) } as DOMRect;
  });
  Object.defineProperty(window, 'innerHeight', { configurable: true, value: 800 });
  Object.defineProperty(window, 'scrollY', { configurable: true, value: 1200 });
  Object.defineProperty(document.documentElement, 'scrollHeight', { configurable: true, value: 2000 });
}

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
  Object.defineProperty(window, 'innerHeight', { configurable: true, value: 768 });
  Object.defineProperty(window, 'scrollY', { configurable: true, value: 0 });
  delete (document.documentElement as { scrollHeight?: number }).scrollHeight;
});

describe('useScrollSpy at the end of the page', () => {
  it('marks the section filling the window, not a short last one below it', () => {
    page({ top: [-1200, -400], rollout: [-400, 700], appearance: [700, 800] });
    const { result } = renderHook(() => useScrollSpy(['top', 'rollout', 'appearance']));
    expect(result.current).toBe('rollout');
  });

  it('marks the last section when it fills the window', () => {
    page({ top: [-1200, -400], rollout: [-400, 100], appearance: [100, 800] });
    const { result } = renderHook(() => useScrollSpy(['top', 'rollout', 'appearance']));
    expect(result.current).toBe('appearance');
  });
});
