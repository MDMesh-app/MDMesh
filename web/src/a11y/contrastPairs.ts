// Every foreground/background token pair the console paints, with the contrast it must reach (owner's standard:
// WCAG 2.2 AA with 4.5:1 for all normal text, 3:1 for large text and for non-text UI per 1.4.11).
// tokenContrast.test.ts fails when a pair drops below its minimum, in either theme. A new token, or an existing
// one used on a new background, gets its row here.

export type PairKind =
  /** Normal-size text: 4.5:1. */
  | 'text'
  /** Non-text UI that carries meaning (input and icon-button edges, selected-state rings, focus ring, toggles, status
   *  marks, chart fills): 3:1. componentEdges.test.ts checks the components really paint with these tokens. */
  | 'ui'
  /** Disabled controls: exempt under WCAG, listed for the record only (no minimum). */
  | 'exempt';

export interface ContrastPair {
  /** Where it shows. */
  element: string;
  fg: string;
  bg: string;
  kind: PairKind;
  /** The opaque surface a translucent `bg` sits on (default --surface). */
  base?: string;
}

export const MIN: Record<PairKind, number> = { text: 4.5, ui: 3, exempt: 0 };

/**
 * Neutral grounds text can sit on: page, card, dialog, field, tracks, sunken panels, selected rows, hover washes,
 * tonal fills (secondary buttons, segmented tracks, neutral chips), raised segments.
 */
const NEUTRAL = [
  'app', 'surface', 'surface-raised', 'field', 'select-bg', 'select-bg-hover', 'surface-2', 'surface-sunken',
  'row-selected', 'hover', 'fill', 'seg-selected',
];

const SWITCH_GROUNDS = ['app', 'surface', 'surface-raised', 'surface-2', 'hover', 'ok-soft', 'warn-soft', 'alert-soft'];

const grid = (element: string, fgs: string[], bgs: string[], kind: PairKind): ContrastPair[] =>
  fgs.flatMap((fg) => bgs.map((bg) => ({ element, fg, bg, kind })));

export const PAIRS: ContrastPair[] = [
  // ---- text on neutral grounds ----
  ...grid('Body, label and help text', ['text', 'text-2', 'secondary', 'ink'], NEUTRAL, 'text'),
  ...grid('Status text (Status.tsx stext, Field ok/error)', ['ok-ink', 'warn-ink', 'alert-ink', 'idle-ink'], NEUTRAL, 'text'),
  { element: 'Placeholder text', fg: 'placeholder', bg: 'field', kind: 'text' },
  { element: 'Placeholder text on raised surface (Command Palette)', fg: 'placeholder', bg: 'surface-raised', kind: 'text' },
  ...grid('Secondary button label, hovered and pressed', ['ink', 'text-2'], ['fill-hover', 'fill-pressed'], 'text'),
  { element: 'Placeholder in a read-only input', fg: 'placeholder', bg: 'app', kind: 'text' },
  { element: 'Placeholder in a disabled input', fg: 'placeholder', bg: 'surface-sunken', kind: 'text' },
  // ---- tone text on its own soft fill (Badge, StatusPill, Callout, Toast icon) ----
  { element: 'OK badge / pill / callout', fg: 'ok-ink', bg: 'ok-soft', kind: 'text' },
  { element: 'OK success panel', fg: 'ok-ink', bg: 'ok-wash', kind: 'text' },
  { element: 'Text on success panel', fg: 'text-2', bg: 'ok-wash', kind: 'text' },
  { element: 'Warning badge / pill / callout', fg: 'warn-ink', bg: 'warn-soft', kind: 'text' },
  { element: 'Alert badge / pill / callout', fg: 'alert-ink', bg: 'alert-soft', kind: 'text' },
  { element: 'Danger menu item / button', fg: 'alert-ink', bg: 'alert-soft', kind: 'text' },
  { element: 'Danger button hover', fg: 'alert-ink', bg: 'alert-soft-hover', kind: 'text' },
  { element: 'Idle badge / pill (a grey fill)', fg: 'idle-ink', bg: 'fill', kind: 'text' },
  { element: 'Body text in a warning callout', fg: 'text', bg: 'warn-soft', kind: 'text' },
  { element: 'Body text in an alert callout', fg: 'text', bg: 'alert-soft', kind: 'text' },
  { element: 'Body text in an OK callout', fg: 'text', bg: 'ok-soft', kind: 'text' },
  // ---- inverted ----
  { element: 'Primary button / ink badge', fg: 'on-ink', bg: 'ink', kind: 'text' },
  { element: 'Primary button hover', fg: 'on-ink', bg: 'ink-hover', kind: 'text' },
  { element: 'Primary button pressed', fg: 'on-ink', bg: 'ink-pressed', kind: 'text' },
  { element: 'Destructive confirm button', fg: 'on-danger', bg: 'danger', kind: 'text' },
  { element: 'Destructive confirm button hover', fg: 'on-danger', bg: 'danger-hover', kind: 'text' },
  // ---- non-text: control boundaries ----
  // A field's edge against the field/select inside it and the real host grounds around it (card, raised dialog/popover,
  // page, sunken panel). Inputs never sit on --surface-2 (nav fill / letter tiles).
  ...grid('Text input / select / checkbox border, at rest and hovered', ['input-border', 'input-border-hover'],
    ['field', 'select-bg', 'select-bg-hover', 'surface', 'surface-raised', 'app', 'surface-sunken'], 'ui'),
  // Owner's rule, "inputs strong, buttons soft": the colour picker takes --control-border; icon-only buttons and the
  // password toggle are bare buttons whose icon carries the 3:1 ("Icon in a button" below); text buttons are filled
  // or bare, with no edge (exempt rows below).
  ...grid('Colour picker edge', ['control-border'], ['surface', 'surface-raised', 'app', 'surface-sunken'], 'ui'),
  { element: 'Invalid input border', fg: 'alert', bg: 'surface', kind: 'ui' },
  { element: 'Warning input border', fg: 'warn', bg: 'surface', kind: 'ui' },
  // The selected tab's 2px indicator sits on the page or a card.
  ...grid('Selected tab indicator', ['ink'], ['surface', 'app'], 'ui'),
  // A checked checkbox is an ink box (a focused field's edge is the focus ring, below).
  ...grid('Checked checkbox', ['ink'], ['field', 'surface', 'surface-raised', 'surface-sunken'], 'ui'),
  // ---- non-text: focus ring (2px brand-green outline, offset onto the ground) ----
  ...grid('Focus ring', ['focus'], [...NEUTRAL, 'ok-soft', 'warn-soft', 'alert-soft'], 'ui'),
  // ---- non-text: toggle ----
  // A switch sits on a card, the page, a sunken panel, a hovered row or a callout; with no ring, the track alone is
  // its 3:1 edge on each.
  ...grid('Toggle off: filled track on its ground', ['switch-off'], SWITCH_GROUNDS, 'ui'),
  { element: 'Toggle off: knob on the track', fg: 'switch-off-knob', bg: 'switch-off', kind: 'ui' },
  ...grid('Toggle on: track on its ground', ['switch-on'], SWITCH_GROUNDS, 'ui'),
  { element: 'Toggle on: knob on the track', fg: 'switch-on-knob', bg: 'switch-on', kind: 'ui' },
  // ---- non-text: status marks and chart fills ----
  ...grid('Status dot / bar fill', ['online', 'warn', 'alert', 'muted'], ['surface', 'app', 'row-selected', 'surface-2'], 'ui'),
  ...grid('Offline dot / bar fill', ['offline'], ['surface', 'app', 'row-selected'], 'ui'),
  ...grid('Bar fill on its track', ['online', 'warn', 'alert', 'offline', 'secondary'], ['line-soft'], 'ui'),
  // A bar also sits off a card (a page summary, a hovered row): its track must stay opaque to keep the 3:1.
  ...['app', 'surface-2'].flatMap((base) =>
    grid(`Bar fill on its track (over ${base})`, ['online', 'warn', 'alert', 'offline'], ['line-soft'], 'ui').map((p) => ({ ...p, base })),
  ),
  // The "not reported" segment is a light fill (--bar-idle) whose edge is a 1px --muted ring (Bars.css).
  ...grid('Not-reported bar segment ring', ['muted'], ['surface', 'app', 'line-soft'], 'ui'),
  { element: 'Sidebar update dot (ok) on its card', fg: 'online', bg: 'app', kind: 'ui' },
  // ---- icons that carry meaning ----
  ...grid('Icon in a button / nav item', ['text-2', 'secondary'], ['surface', 'surface-raised', 'hover', 'surface-2', 'fill', 'fill-hover'], 'ui'),
  // Washes and tonal fills are translucent, so they are also checked on the page and on raised grounds, not only on
  // a card: a bare button in a page header, a secondary button in a dialog's footer band.
  ...['app', 'surface-raised', 'surface-2', 'surface-sunken'].flatMap((base) => [
    ...grid(`Control label on a wash or fill (over ${base})`, ['text', 'text-2', 'ink'], ['hover', 'pressed', 'fill', 'fill-hover', 'fill-pressed'], 'text'),
    ...grid(`Icon on a wash or fill (over ${base})`, ['secondary'], ['hover', 'pressed', 'fill', 'fill-hover'], 'ui'),
    ...grid(`Segment label on its track (over ${base})`, ['secondary'], ['fill'], 'text'),
    ...grid(`Idle badge / pill (over ${base})`, ['idle-ink'], ['fill'], 'text'),
  ].map((p) => ({ ...p, base }))),
  // ---- soft by design: exempt, recorded (1.4.11 asks no edge of a control its visible label identifies) ----
  { element: 'Secondary text button and filled icon button (a tonal fill, no edge)', fg: 'fill', bg: 'surface', kind: 'exempt' },
  { element: 'Danger text button (a red tint, no edge)', fg: 'alert-soft', bg: 'surface', kind: 'exempt' },
  // Selected segment and current nav item: shown by a raised or tinted fill and the label's weight and ink (the label
  // is text, 1.4.1: never colour alone); their fills are recorded, not held to 3:1.
  { element: 'Selected segment fill on its track', fg: 'seg-selected', bg: 'fill', kind: 'exempt' },
  { element: 'Current nav item fill on the sidebar', fg: 'surface-2', bg: 'surface', kind: 'exempt' },
  { element: 'Current section-nav item fill on the page', fg: 'surface-2', bg: 'app', kind: 'exempt' },
  { element: 'Card and panel border (decorative)', fg: 'border', bg: 'app', kind: 'exempt' },
  // ---- disabled: exempt, recorded ----
  { element: 'Disabled text (faint)', fg: 'faint', bg: 'surface', kind: 'exempt' },
  { element: 'Disabled button, any variant (faint on the quiet fill)', fg: 'faint', bg: 'fill', kind: 'exempt' },
  { element: 'Disabled input text (on the sunken ground)', fg: 'disabled-ink', bg: 'surface-sunken', kind: 'exempt' },
  { element: 'Disabled input edge (quieter than 3:1)', fg: 'border-strong', bg: 'surface', kind: 'exempt' },
];
