// The DOM test setup: runs before every jsdom test file (test/setup.ts).
import { cleanup, configure } from '@testing-library/react';
import { afterEach, vi } from 'vitest';
import { resetConnectionForTests } from '../api/connection';
import { readHistoryAgain } from '../whatsnew/seen';
import { takePendingCalls } from './pending';

// Each page is lazy, so whichever test reaches one first compiles and renders it cold, which a busy machine stretches
// past Testing Library's 1 s default. The test limit that goes with this wait is `test.testTimeout` in vite.config.ts.
// A `{ timeout }` passed to one call beats this value, so tests don't pass one.
configure({ asyncUtilTimeout: 10_000 });

// jsdom has no matchMedia; the shell and the theme read it. Every query answers "no match" (desktop, light).
const mediaList = (query: string, matches = false) => ({
  matches,
  media: query,
  onchange: null,
  addEventListener: () => {},
  removeEventListener: () => {},
  addListener: () => {},
  removeListener: () => {},
  dispatchEvent: () => false,
});
Object.defineProperty(window, 'matchMedia', { configurable: true, value: (query: string) => mediaList(query) });

/**
 * For one test, matchMedia answers as a browser whose settings match `matches` (a phone width, reduced motion). The
 * afterEach below restores it.
 */
export function matchQueries(matches: (query: string) => boolean) {
  vi.spyOn(window, 'matchMedia').mockImplementation((query) => mediaList(query, matches(query)) as unknown as MediaQueryList);
}

// Radix (Select, menus, popovers) uses pointer capture and scrollIntoView, which jsdom lacks.
if (!Element.prototype.hasPointerCapture) {
  Element.prototype.hasPointerCapture = () => false;
  Element.prototype.setPointerCapture = () => {};
  Element.prototype.releasePointerCapture = () => {};
}
if (!Element.prototype.scrollIntoView) Element.prototype.scrollIntoView = () => {};

// jsdom has no ResizeObserver (the save bar watches its own height) and no scrolling.
if (!('ResizeObserver' in window)) {
  Object.defineProperty(window, 'ResizeObserver', {
    configurable: true,
    value: class ResizeObserver {
      observe() {}
      unobserve() {}
      disconnect() {}
    },
  });
}
window.scrollTo = () => {};

afterEach(() => {
  // A test that ends with an API call unanswered ended before its page finished loading: its last assertions saw a
  // half-loaded page, and the rest of the load would run into the next test. Read before cleanup() unmounts the page
  // (which aborts its calls), and fail after it, so the next test still starts clean.
  const unanswered = takePendingCalls();
  cleanup();
  localStorage.clear();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  // What's new's memory of this page load (seen.ts) goes with the storage: the next test is a new page load.
  readHistoryAgain();
  // A test that lost the server leaves it lost for the next one otherwise (api/connection.ts).
  resetConnectionForTests();
  if (unanswered) {
    throw new Error(
      `The test ended with ${unanswered} API call(s) not yet answered: end it with await settled(), or with an assertion on what the load shows (a test that holds an answer on purpose answers or aborts it first).`,
    );
  }
});
