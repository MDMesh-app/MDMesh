const ITEM = 'li, tr';
const DIALOG = '[role="dialog"], [role="alertdialog"]';
/** A Modal's body (ui/Modal.tsx), under its title and Close button. */
const DIALOG_BODY = '.v2-modal__body';
/** A Modal's footer, with its actions. */
const DIALOG_FOOT = '.v2-modal__foot';

/** What can take focus (a hidden input can't: focusing it does nothing). Shared with Modal. */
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

/**
 * On the page and able to take focus: not removed, not disabled (an opener its dialog's action switched off, as Return
 * to kiosk while the device enters it; a busy one is pending, ui/Button, and keeps focus), and not in a region switched
 * off with `inert` (a closed bulk bar).
 */
const usable = (el: Element | null): el is Element =>
  !!el?.isConnected && !el.matches(':disabled') && !el.closest('[inert]');

/**
 * Focus back where `place` was: its element while it is still usable. When that element is gone or switched off,
 * and focus with it, the nearest thing still there: the first control of its own list item (the item stayed, its
 * control changed), of the next item, or of the previous one (the item went: a Delete); else the dialog it was in (as
 * when it opened: a control in its body, else its footer's first, the safe Cancel); else the page's main region. So
 * focus never falls to the page body, nor out of an open dialog. Focus that something else has taken by then (a page
 * the action opened) stays where it is. `options` go to the focus call (`preventScroll` keeps the page where it is).
 */
export function focusPlace(place: FocusPlace, options?: FocusOptions) {
  if (usable(place.el)) {
    place.el.focus(options);
    return;
  }
  const active = document.activeElement;
  if (active && active !== document.body) return;
  const first = (x: Element | null) => (usable(x) ? x.querySelector<HTMLElement>(FOCUSABLE) : null);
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

/** The page's main region: where focus goes when nothing it stood on is left (and a dialog had no opener). */
export function focusMain() {
  document.getElementById('v2-main')?.focus({ preventScroll: true });
}
