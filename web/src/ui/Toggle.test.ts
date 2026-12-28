// Toggle geometry parity: travel distance is derived from track width, padding and knob size (32 - 2*2 - 12 = 16px)
// so the knob lands flush with the right padding on every switch in the console.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { parseTokens } from '../a11y/contrast';

const SRC = resolve(import.meta.dirname, '..');
const TOKENS_CSS = readFileSync(resolve(SRC, 'tokens.css'), 'utf8');
const TOGGLE_CSS = readFileSync(resolve(SRC, 'ui/Toggle.css'), 'utf8');

function pxToken(tokens: Record<string, string>, name: string): number {
  const raw = tokens[name];
  if (!raw) throw new Error(`missing token --${name}`);
  const ref = /^var\(--([a-z0-9-]+)\)$/.exec(raw);
  if (ref) return pxToken(tokens, ref[1]);
  const m = /^([\d.]+)px$/.exec(raw);
  if (!m) throw new Error(`non-px token --${name}: ${raw}`);
  return Number(m[1]);
}

describe('Toggle geometry', () => {
  it('derives --toggle-travel from track, padding and knob tokens and uses it for both on and on:active states', () => {
    expect(TOGGLE_CSS).toContain('--toggle-w: var(--control-sm);');
    expect(TOGGLE_CSS).toContain('--toggle-h: var(--icon-md);');
    expect(TOGGLE_CSS).toContain('--toggle-pad: var(--indicator);');
    expect(TOGGLE_CSS).toContain('--toggle-knob: var(--space-3);');
    expect(TOGGLE_CSS).toContain('--toggle-travel: calc(var(--toggle-w) - var(--toggle-pad) * 2 - var(--toggle-knob));');

    expect(TOGGLE_CSS).toContain('transform: translateX(var(--toggle-travel));');
    expect(TOGGLE_CSS).toContain('transform: translateX(var(--toggle-travel)) scale(var(--toggle-knob-press));');

    const { light } = parseTokens(TOKENS_CSS);
    const w = pxToken(light, 'control-sm');
    const pad = pxToken(light, 'indicator');
    const knob = pxToken(light, 'space-3');
    const travel = w - pad * 2 - knob;
    expect(travel).toBe(16);
    // Symmetric resting gaps: 2px left when off, 2px right when on.
    expect(pad + travel + knob + pad).toBe(w);
  });
});
