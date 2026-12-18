// jsdom parses a stylesheet and cascades it (selectors, specificity, order, var()), but lays nothing out and ignores
// @media and @container. `applyCssAt` adds a sheet as it stands at one window width and container widths: the blocks
// whose condition holds there unwrapped, the rest dropped. A test then reads getComputedStyle of real markup, so a
// later rule that undoes a checked style fails it as it would in a browser.

/** Whether an @media condition holds at `width` on a screen with a mouse: max-width and hover; nothing else does. */
function mediaHolds(media: string, width: number): boolean {
  const max = /^\(max-width: (\d+)px\)$/.exec(media);
  if (max) return width <= Number(max[1]);
  return media === '(hover: hover)';
}

/** Whether a named @container condition, `name (width < Npx)`, holds at the container widths given. */
function containerHolds(condition: string, containers: Record<string, number>): boolean {
  const m = /^([\w-]+) \(width < (\d+)px\)$/.exec(condition);
  return !!m && m[1] in containers && containers[m[1]] < Number(m[2]);
}

/** Adds `css` to the document as it applies at window `width` and the named `containers`' widths. Remove it after. */
export function applyCssAt(css: string, width: number, containers: Record<string, number> = {}): HTMLStyleElement {
  const parsed = document.createElement('style');
  parsed.textContent = css;
  document.head.append(parsed);
  const rules = [...parsed.sheet!.cssRules].flatMap((r) => {
    if (r instanceof CSSMediaRule) return mediaHolds(r.media.mediaText, width) ? [...r.cssRules] : [];
    if (r instanceof CSSContainerRule) return containerHolds(r.conditionText, containers) ? [...r.cssRules] : [];
    return [r];
  });
  parsed.remove();
  const sheet = document.createElement('style');
  sheet.textContent = rules.map((r) => r.cssText).join('\n');
  document.head.append(sheet);
  return sheet;
}
