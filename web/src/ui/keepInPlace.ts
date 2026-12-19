/** How long a pressed control is held in place while what it changed settles (a list that swaps, a section folding). */
export const KEEP_IN_PLACE_MS = 1500;

/** What ends the hold: the user moving the page or pressing again. Capture, so the next press ends it before it starts its own. */
const USER_EVENTS = ['wheel', 'touchmove', 'keydown', 'pointerdown'] as const;

let stopHold: (() => void) | null = null;
/** The page's least height (the shell's --shell-floor), so it stays scrolled where it was, and the control it is for. */
let floor = 0;
let floorFor: HTMLElement | null = null;
/** The block holding space above itself (a pager under a list that got shorter at the top of the page). */
let lifted: HTMLElement | null = null;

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
    floorFor = null;
  }
}

/** The floor comes down as the user scrolls back up, so it never adds space below what they've seen; it goes with the control. */
function onScroll() {
  if (!floorFor?.isConnected) setFloor(0);
  else setFloor(Math.min(floor, window.scrollY + window.innerHeight));
}

/**
 * The control itself, or, where the page has drawn it again (each app source draws its own tab row), the one inside
 * the page with its tag and name.
 */
function current(el: HTMLElement) {
  if (el.isConnected) return el;
  const name = el.getAttribute('aria-label');
  if (!name) return null;
  const all = main()?.querySelectorAll<HTMLElement>(el.tagName) ?? [];
  return [...all].find((n) => n.getAttribute('aria-label') === name) ?? null;
}

function releaseLift() {
  lifted?.style.removeProperty('margin-top');
  lifted = null;
}

/** Lets the page be its own height again (a page change). */
export function releaseFloor() {
  if (floor) setFloor(0);
  releaseLift();
}

/**
 * Keeps a control the user just pressed where it is on screen while what it changes settles. A switcher whose list
 * gets shorter below it makes the page shorter, and a page scrolled near its end is pulled up to the new end, so it
 * snaps up under the pointer; content above the control changing moves it too. So each frame, until the user
 * scrolls, types or presses again or KEEP_IN_PLACE_MS pass, the page scrolls back by however far the control moved,
 * before the frame paints. Where the page has got too short for that, it keeps the height that needs (a floor under
 * the shell), given back as the user scrolls up. Nothing animates: the content changes, the view stays. Only on the
 * page (a dialog scrolls its own body). Called by the controls that swap content in place (Segmented, Tabs, LinkTabs,
 * Toggle, Select, a filter Chip, Pagination) before they report the change.
 *
 * `room`, for a control under the list it changes (a pager): where the page is too near its top to scroll up as far
 * as the control moved, that block takes the rest as space above itself, until the next press or page change.
 */
export function keepInPlace(pressed: HTMLElement | null, room?: HTMLElement | null) {
  stopHold?.();
  if (!pressed || !main()?.contains(pressed)) return;
  let el = pressed;
  const top = el.getBoundingClientRect().top;
  releaseLift();
  const until = performance.now() + KEEP_IN_PLACE_MS;
  let frame = 0;
  const stop = () => {
    cancelAnimationFrame(frame);
    for (const t of USER_EVENTS) window.removeEventListener(t, stop, true);
    if (stopHold === stop) stopHold = null;
  };
  const hold = () => {
    const now = current(el);
    if (!now || performance.now() > until) return stop();
    el = now;
    const moved = el.getBoundingClientRect().top - top;
    if (Math.abs(moved) >= 0.5) {
      const want = window.scrollY + moved;
      if (want < 0 && room?.isConnected) {
        lifted = room;
        room.style.marginTop = `${(parseFloat(room.style.marginTop) || 0) - want}px`;
      }
      const y = Math.max(0, want);
      if (y + window.innerHeight > document.documentElement.scrollHeight) {
        floorFor = el;
        setFloor(y + window.innerHeight);
      }
      window.scrollTo(window.scrollX, y);
    }
    frame = requestAnimationFrame(hold);
  };
  for (const t of USER_EVENTS) window.addEventListener(t, stop, { capture: true, passive: true });
  stopHold = stop;
  frame = requestAnimationFrame(hold);
}
