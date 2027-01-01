// jsdom parses a stylesheet and cascades it (selectors, specificity, order, var()), but lays nothing out and ignores
// @media and @container. `applyCssAt` adds a sheet as it stands at one window width and container widths: the blocks
// whose condition holds there unwrapped, the rest dropped. A test then reads getComputedStyle of real markup, so a
// later rule that undoes a checked style fails it as it would in a browser.

/** The @media features this helper knows, on a screen with a mouse, motion and no forced colours. */
const MEDIA: Record<string, boolean> = {
  '(hover: hover)': true,
  '(hover: none)': false,
  '(pointer: coarse)': false,
  '(forced-colors: active)': false,
  '(prefers-reduced-motion: reduce)': false,
};

function mediaFeatureHolds(feature: string, width: number, full: string): boolean {
  const max = /^\(max-width: (\d+)px\)$/.exec(feature);
  if (max) return width <= Number(max[1]);
  if (feature in MEDIA) return MEDIA[feature];
  throw new Error(`applyCssAt can't evaluate @media ${full}`);
}

/** Whether an @media condition holds at `width`. One it can't read throws, so a test can't pass on the wrong look. */
function mediaHolds(media: string, width: number): boolean {
  // Evaluate every branch and clause without short-circuiting so an unknown feature never hides behind a true branch.
  const branches = media.split(',').map((branch) => {
    const clauses = branch.trim().split(/\s+and\s+/);
    return clauses.map((c) => mediaFeatureHolds(c.trim(), width, media)).every(Boolean);
  });
  return branches.some(Boolean);
}

/**
 * Whether a named @container condition, `name (width < Npx)`, holds at the container widths given. A container not
 * given counts as wide; a condition of another form throws.
 */
function containerHolds(condition: string, containers: Record<string, number>): boolean {
  const m = /^([\w-]+) \(width < (\d+)px\)$/.exec(condition);
  if (!m) throw new Error(`applyCssAt can't evaluate @container ${condition}`);
  return m[1] in containers && containers[m[1]] < Number(m[2]);
}

/** The rules that apply at `width` and `containers`, with the blocks that hold unwrapped, nested ones too. */
function rulesAt(rules: CSSRuleList, width: number, containers: Record<string, number>): CSSRule[] {
  return [...rules].flatMap((r) => {
    if (r instanceof CSSMediaRule) return mediaHolds(r.media.mediaText, width) ? rulesAt(r.cssRules, width, containers) : [];
    if (r instanceof CSSContainerRule) return containerHolds(r.conditionText, containers) ? rulesAt(r.cssRules, width, containers) : [];
    if (r instanceof CSSSupportsRule) throw new Error(`applyCssAt can't evaluate @supports ${r.conditionText}`);
    return [r];
  });
}

/** Adds `css` to the document as it applies at window `width` and the named `containers`' widths. Remove it after. */
export function applyCssAt(css: string, width: number, containers: Record<string, number> = {}): HTMLStyleElement {
  const parsed = document.createElement('style');
  parsed.textContent = css;
  document.head.append(parsed);
  try {
    const rules = rulesAt(parsed.sheet!.cssRules, width, containers);
    const sheet = document.createElement('style');
    sheet.textContent = rules.map((r) => r.cssText).join('\n');
    document.head.append(sheet);
    return sheet;
  } finally {
    parsed.remove();
  }
}
