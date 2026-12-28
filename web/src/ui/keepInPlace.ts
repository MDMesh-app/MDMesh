import { useLayoutEffect } from 'react';
import { useLocation } from 'react-router';

/** The page's least height (the shell's --shell-floor). */
let floor = 0;

const main = () => document.getElementById('v2-main');

function setFloor(px: number) {
  const shell = main()?.closest<HTMLElement>('.v2-shell');
  floor = px > window.innerHeight ? Math.ceil(px) : 0;
  if (floor) {
    shell?.style.setProperty('--shell-floor', `${floor}px`);
    window.addEventListener('scroll', onScroll, { passive: true });
  } else {
    shell?.style.removeProperty('--shell-floor');
    window.removeEventListener('scroll', onScroll);
  }
}

/**
 * The floor comes down as the user scrolls back up, so it never adds space below what they've seen. It doesn't follow
 * the control: one the page draws again (the Apps source tabs) would drop it at the next scroll and snap the page.
 */
function onScroll() {
  setFloor(Math.min(floor, window.scrollY + window.innerHeight));
}

/** Lets the page be its own height again. */
export function releaseFloor() {
  if (floor) setFloor(0);
}

/** A page is its own height: the floor a press gave the last one goes, with its scroll listener (the shell calls it). */
export function useFloorPerPage() {
  const { pathname } = useLocation();
  useLayoutEffect(releaseFloor, [pathname]);
}

/**
 * Keeps the page from getting shorter than what is on screen when the user presses a control. A switcher whose list
 * gets shorter below it made the page shorter, and the browser pulled a page scrolled near its end up to the new end,
 * so the switcher snapped up under the pointer. At the press the shell takes the bottom of the view as its least
 * height (`--shell-floor`), so nothing has to scroll; the floor comes down as the user scrolls up and goes on a page
 * change. Nothing animates. Only on the page (a dialog scrolls its own body). Called by the controls that swap content
 * below them (Segmented, Tabs, LinkTabs, Toggle, Select, a filter Chip) before they report the change. A control
 * under what it changes sits in `[data-no-floor]` (the pager): the floor would leave it above the view, over blank page.
 */
export function keepInPlace(pressed: HTMLElement | null) {
  if (!pressed || !main()?.contains(pressed) || pressed.closest('[data-no-floor]')) return;
  setFloor(Math.max(floor, window.scrollY + window.innerHeight));
}
