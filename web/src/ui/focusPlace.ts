const ITEM = 'li, tr';
const DIALOG = '[role="dialog"], [role="alertdialog"]';
/** A Modal's body (ui/Modal.tsx), under its title and Close button. */
const DIALOG_BODY = '.v2-modal__body';
/** A Modal's footer, with its actions. */
const DIALOG_FOOT = '.v2-modal__foot';

/** What can take focus (a hidden input can't: focusing it does nothing). Shared with Modal and Table. */
export const FOCUSABLE =
  'a[href], button:not([disabled]), input:not([disabled]):not([type="hidden"]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

/**
 * Where focus stood: the element; the list item (li or tr) it sits in, with that item's neighbours; and the dialog it
 * sits in, if any (a list inside a dialog).
 */
export interface FocusPlace {
  el: HTMLElement;
  item: Element | null;
  next: Element | null;
  prev: Element | null;
  dialog: HTMLElement | null;
}

export function placeOf(el: HTMLElement): FocusPlace {
  const item = el.closest(ITEM);
  return {
    el,
    item,
    next: item?.nextElementSibling ?? null,
    prev: item?.previousElementSibling ?? null,
    dialog: el.closest<HTMLElement>(DIALOG),
  };
}

/** On the page and able to take focus: not removed, not disabled, and not in a region switched off with `inert`. */
const usable = (el: Element | null): el is Element =>
  !!el?.isConnected && !el.closest('[inert]') && !el.matches(':disabled');

/** Page changes on their way (leavePage). */
let leaving = 0;

/**
 * A page change is on its way, once the dialogs and menus now closing have played their exit (ui/useExit's
 * afterExits). Until `release` is called, focus going back to a place on the page in the main region (a closing
 * dialog's opener) isn't put back: the next page removes that place, and the shell's page-change focus (AppShell's
 * holdPageFocus) moves focus to the new page. A place outside the page (a sidebar link) gets focus back as usual.
 * Returns `release`.
 */
export function leavePage() {
  leaving += 1;
  let held = true;
  return () => {
    if (!held) return;
    held = false;
    leaving -= 1;
  };
}

/** Inside the page the main region shows, which a page change replaces. */
function onPage(el: Element) {
  const main = document.getElementById('v2-main');
  return !!main && main !== el && main.contains(el);
}

/**
 * Focus back where `place` was: its element while it is still usable. When that element is gone or switched off,
 * and focus with it, the nearest thing still there: the first control of its own list item (the item stayed, its
 * control changed), of the next item, or of the previous one (the item went: a Delete); else the dialog it was in (as
 * when it opened: a control in its body, else its footer's first, the safe Cancel); else the page's main region. So
 * focus never falls to the page body, nor out of an open dialog. Focus that something else has taken by then (a page
 * the action opened) stays where it is. While a page change is on its way (leavePage), a place on the page, or one
 * already gone, is left to the page change. `options` go to the focus call (`preventScroll` keeps the page where it is).
 */
export function focusPlace(place: FocusPlace, options?: FocusOptions) {
  if (leaving > 0 && (!place.el.isConnected || onPage(place.el))) return;
  if (usable(place.el)) {
    place.el.focus(options);
    return;
  }
  const active = document.activeElement;
  if (active && active !== document.body) return;
  const first = (x: Element | null) =>
    usable(x) ? (Array.from(x.querySelectorAll<HTMLElement>(FOCUSABLE)).find(usable) ?? null) : null;
  const near = first(place.item) ?? first(place.next) ?? first(place.prev);
  if (near) {
    near.focus(options);
  } else if (place.dialog && usable(place.dialog)) {
    // As the dialog focuses when it opens (Modal): a control in its body, then its footer's, before the header's Close.
    const { dialog } = place;
    const inside = first(dialog.querySelector(DIALOG_BODY)) ?? first(dialog.querySelector(DIALOG_FOOT));
    (inside ?? first(dialog) ?? dialog).focus(options);
  } else {
    focusMain();
  }
}

/**
 * Something leaving (`el`: a bar, a Collapse) that held focus gives it back to `place`, else to the main region,
 * without scrolling. Focus that moved on by itself (out of `el`) stays put.
 */
export function handFocusBack(el: Element | null, place: FocusPlace | null) {
  const active = document.activeElement;
  if (active && active !== document.body && !el?.contains(active)) return;
  if (active instanceof HTMLElement && active !== document.body) active.blur();
  if (place) focusPlace(place, { preventScroll: true });
  else focusMain();
}

/** The page's main region: where focus goes when nothing it stood on is left (and a dialog had no opener). */
export function focusMain() {
  document.getElementById('v2-main')?.focus({ preventScroll: true });
}
