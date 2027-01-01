// Invariants for Input, Select, SearchInput, Checkbox and RoleCard CSS:
// 1. Focus always outranks hover (hovering a focused control never drops its focus ring/border).
// 2. Resting, hover and focus box-shadow tokens share identical inset/outset slot structure in both themes so CSS
//    transitions interpolate smoothly in one curve instead of snapping at 50%.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import postcss, { type Container, type Rule } from 'postcss';
import { describe, expect, it } from 'vitest';
import { parseTokens } from '../a11y/contrast';

/** All rules inside `container` whose selector list includes `target` (normalized for whitespace). */
function rulesMatching(container: Container, target: string): Rule[] {
  const norm = (s: string) => s.replace(/\s+/g, ' ').trim();
  const want = norm(target);
  const out: Rule[] = [];
  container.walkRules((rule) => {
    if (rule.selectors.some((sel) => norm(sel) === want)) out.push(rule);
  });
  return out;
}

/** Declaration value for `prop` across matching rules (last wins), or undefined if absent. */
function declValue(rules: Rule[], prop: string): string | undefined {
  let value: string | undefined;
  for (const rule of rules) {
    rule.walkDecls(prop, (d) => {
      value = d.value.trim();
    });
  }
  return value;
}

/** All top-level or nested at-rules matching `name` and normalized `params`. */
function atRulesMatching(css: string, name: string, params: string) {
  const norm = (s: string) => s.replace(/\s+/g, ' ').trim();
  const want = norm(params);
  const root = postcss.parse(css);
  const out: Container[] = [];
  root.walkAtRules(name, (at) => {
    if (norm(at.params) === want) out.push(at);
  });
  return out;
}

const SRC = resolve(import.meta.dirname, '..');
const TOKENS_CSS = readFileSync(resolve(SRC, 'tokens.css'), 'utf8');
const INPUT_CSS = readFileSync(resolve(SRC, 'ui/Input.css'), 'utf8');
const USERS_CSS = readFileSync(resolve(SRC, 'pages/users/UsersSection.css'), 'utf8');
const CONFIG_EDITOR_CSS = readFileSync(resolve(SRC, 'pages/ConfigEditorPage.css'), 'utf8');

/** Resolve nested var(--x) references inside a CSS custom property value. */
function expandVars(tokens: Record<string, string>, raw: string, depth = 0): string {
  if (depth > 8) throw new Error(`var() cycle expanding "${raw}"`);
  return raw.replace(/var\(--([a-z0-9-]+)\)/g, (_, name: string) => {
    const target = tokens[name];
    if (target === undefined) throw new Error(`missing token --${name}`);
    return expandVars(tokens, target, depth + 1);
  });
}

/** Split a CSS box-shadow value into top-level layers (ignoring commas inside rgb()/rgba()). */
function shadowLayers(value: string): string[] {
  const out: string[] = [];
  let depth = 0;
  let start = 0;
  for (let i = 0; i < value.length; i++) {
    const ch = value[i];
    if (ch === '(') depth++;
    else if (ch === ')') depth--;
    else if (ch === ',' && depth === 0) {
      out.push(value.slice(start, i).trim());
      start = i + 1;
    }
  }
  const tail = value.slice(start).trim();
  if (tail) out.push(tail);
  return out;
}

/** Signature of each shadow layer: 'inset' or 'outset'. CSS can only interpolate matching signatures. */
function slotSignature(tokens: Record<string, string>, tokenName: string): Array<'inset' | 'outset'> {
  const expanded = expandVars(tokens, tokens[tokenName]);
  return shadowLayers(expanded).map((layer) => (/\binset\b/.test(layer) ? 'inset' : 'outset'));
}

describe('focus > hover precedence in Input.css', () => {
  it('excludes focus states from hover rules and defines focus after hover for input, select, search and check', () => {
    const pairs: Array<[name: string, hover: RegExp, focus: RegExp]> = [
      [
        '.v2-input',
        /\.v2 \.v2-input:hover:where\(:not\([^)]*:focus-visible[^)]*\)\)/,
        /\.v2 \.v2-input:focus-visible\s*\{/,
      ],
      [
        '.v2-select',
        /\.v2 \.v2-select:hover:where\(:not\([^)]*:focus-visible[^)]*\)\)/,
        /\.v2 \.v2-select:focus-visible/,
      ],
      [
        '.v2-search',
        /\.v2 \.v2-search:hover:where\(:not\(:focus-within\)\)/,
        /\.v2 \.v2-search:focus-within\s*\{/,
      ],
      [
        '.v2-check',
        /\.v2 \.v2-check:hover:where\(:not\([^)]*:focus-visible[^)]*\)\)/,
        /\.v2 \.v2-check:focus-visible\s*\{/,
      ],
    ];
    for (const [name, hoverRe, focusRe] of pairs) {
      const hm = hoverRe.exec(INPUT_CSS);
      const fm = focusRe.exec(INPUT_CSS);
      expect(hm, `${name}: hover rule guards against focus`).not.toBeNull();
      expect(fm, `${name}: focus rule present`).not.toBeNull();
      expect(fm!.index, `${name}: focus rule comes after hover rule`).toBeGreaterThan(hm!.index);
    }
  });

  it('keeps .is-invalid and .is-warn after .v2-select hover, focus and open rules', () => {
    const selectFocus = /\.v2 \.v2-select:focus-visible,\s*\.v2 \.v2-select\[data-state='open'\]/.exec(INPUT_CSS);
    const invalid = /\.v2 \.v2-input\.is-invalid\s*\{/.exec(INPUT_CSS);
    const warn = /\.v2 \.v2-input\.is-warn\s*\{/.exec(INPUT_CSS);
    expect(selectFocus).not.toBeNull();
    expect(invalid).not.toBeNull();
    expect(warn).not.toBeNull();
    expect(invalid!.index).toBeGreaterThan(selectFocus!.index);
    expect(warn!.index).toBeGreaterThan(selectFocus!.index);
  });

  it('uses matched shadow tokens on .v2-role-card instead of switching inset/outset slots', () => {
    expect(USERS_CSS).toContain('box-shadow: var(--elev-select);');
    expect(USERS_CSS).toContain('box-shadow: var(--elev-select-hover);');
    expect(USERS_CSS).toContain('box-shadow: var(--elev-select-active);');
  });

  it('bumps --text-input to 16px on mobile/touch viewports to prevent iOS Safari focus auto-zoom', () => {
    const mobileBlocks = atRulesMatching(
      TOKENS_CSS,
      'media',
      '(max-width: 860px), (hover: none) and (pointer: coarse)',
    );
    expect(mobileBlocks.length).toBeGreaterThan(0);
    const mobileV2Rules = mobileBlocks.flatMap((block) => rulesMatching(block, '.v2'));
    expect(declValue(mobileV2Rules, '--text-input')).toBe('16px');

    const inputRoot = postcss.parse(INPUT_CSS);
    expect(declValue(rulesMatching(inputRoot, '.v2 .v2-search__input'), 'font-size')).toBe('var(--text-input)');
  });

  it('replaces browser-native number spinners, autofill washes, Firefox scrollbars, and range slider chrome', () => {
    const inputRoot = postcss.parse(INPUT_CSS);
    const tokensRoot = postcss.parse(TOKENS_CSS);
    const configRoot = postcss.parse(CONFIG_EDITOR_CSS);

    expect(
      declValue(rulesMatching(inputRoot, ".v2 .v2-input[type='number']::-webkit-inner-spin-button"), 'appearance'),
    ).toBe('none');
    expect(
      declValue(rulesMatching(inputRoot, ".v2 .v2-input[type='time']::-webkit-calendar-picker-indicator"), 'cursor'),
    ).toBe('pointer');

    const autofillRules = rulesMatching(
      tokensRoot,
      '.v2 .v2-input:not(:disabled, [data-disabled], [readonly]):-webkit-autofill',
    );
    expect(declValue(autofillRules, '-webkit-text-fill-color')).toBe('var(--text)');
    expect(declValue(autofillRules, 'box-shadow')).toContain('var(--field)');

    const firefoxScrollBlocks = atRulesMatching(TOKENS_CSS, 'supports', 'not selector(::-webkit-scrollbar)');
    expect(firefoxScrollBlocks.length).toBeGreaterThan(0);
    const scrollbarRules = firefoxScrollBlocks.flatMap((block) => rulesMatching(block, ':where(.v2, .v2 *)'));
    expect(declValue(scrollbarRules, 'scrollbar-width')).toBe('thin');

    expect(
      declValue(rulesMatching(configRoot, '.v2 .v2-cfged-sys__slider::-webkit-slider-thumb'), 'border-radius'),
    ).toBe('var(--radius-full)');
    expect(
      declValue(rulesMatching(configRoot, '.v2 .v2-cfged-sys__slider::-moz-range-thumb'), 'border-radius'),
    ).toBe('var(--radius-full)');

    const forcedColorsBlocks = atRulesMatching(CONFIG_EDITOR_CSS, 'media', '(forced-colors: active)');
    const forcedSliderFocus = forcedColorsBlocks.flatMap((block) =>
      rulesMatching(block, '.v2 .v2-cfged-sys__slider:focus-visible'),
    );
    const forcedOutline = declValue(forcedSliderFocus, 'outline');
    expect(forcedOutline).toBeTruthy();
    expect(forcedOutline).not.toBe('none');
  });
});

describe('box-shadow slot parity for smooth focus transitions', () => {
  const themes = parseTokens(TOKENS_CSS);

  it.each(['light', 'dark'] as const)('%s theme keeps matching inset/outset slots across rest, hover and focus', (theme) => {
    const t = themes[theme];
    expect(slotSignature(t, 'elev-field-hover')).toEqual(slotSignature(t, 'elev-field'));
    expect(slotSignature(t, 'elev-field-focus')).toEqual(slotSignature(t, 'elev-field'));

    expect(slotSignature(t, 'elev-select-hover')).toEqual(slotSignature(t, 'elev-select'));
    expect(slotSignature(t, 'elev-select-focus')).toEqual(slotSignature(t, 'elev-select'));
    expect(slotSignature(t, 'elev-select-active')).toEqual(slotSignature(t, 'elev-select'));

    expect(slotSignature(t, 'elev-check-focus')).toEqual(slotSignature(t, 'elev-check'));
    expect(slotSignature(t, 'elev-check-on')).toEqual(slotSignature(t, 'elev-check'));
    expect(slotSignature(t, 'elev-check-on-focus')).toEqual(slotSignature(t, 'elev-check-on'));
  });
});
