import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve as resolvePath } from 'node:path';
import { hex, parseColour, parseTokens, ratio, resolve } from './contrast';

// The location map's fixes are drawn over OpenStreetMap's tiles, not over a console surface: they must reach 3:1
// (1.4.11) against the tiles' own fills in both themes and on both bases, where Muted greys the tiles and the dark
// theme dims them (the filters in LocationMap.css, read from there).
const read = (p: string) => readFileSync(resolvePath(import.meta.dirname, p), 'utf8');
const themes = parseTokens(read('../tokens.css'));
const css = read('../ui/LocationMap.css');
const dim = Number(css.match(/\.leaflet-tile-pane \{\s*filter: brightness\(([\d.]+)\)/)?.[1]);
/** Muted's filters, light then dark: grayscale(1) contrast(c) brightness(b). */
const muted = [...css.matchAll(/--muted \.v2-locmap \.leaflet-tile-pane \{\s*filter: grayscale\(1\) contrast\(([\d.]+)\) brightness\(([\d.]+)\)/g)]
  .map((m) => ({ contrast: Number(m[1]), brightness: Number(m[2]) }));

/** OpenStreetMap Carto's main area and road fills (openstreetmap-carto style/*.mss). */
const TILES: Record<string, string> = {
  land: '#f2efe9',
  'minor road': '#ffffff',
  residential: '#e0dfdf',
  park: '#c8facc',
  forest: '#add19e',
  water: '#aad3df',
  motorway: '#e892a2',
  trunk: '#f9b29c',
  primary: '#fcd6a4',
  secondary: '#f7fabf',
  building: '#d9d0c9',
  commercial: '#f2dad9',
  industrial: '#ebdbe8',
};

type Filter = { grey: boolean; contrast: number; brightness: number };
const FILTERS: Record<'light' | 'dark', Record<'standard' | 'muted', Filter>> = {
  light: { standard: { grey: false, contrast: 1, brightness: 1 }, muted: { grey: true, ...muted[0] } },
  dark: { standard: { grey: false, contrast: 1, brightness: dim }, muted: { grey: true, ...muted[1] } },
};

/** A tile fill under a CSS filter, as Chromium applies it: on the sRGB values, left to right. */
function filtered(v: string, f: Filter): [number, number, number, number] {
  const [r, g, b] = parseColour(v).map((c) => c / 255);
  const grey = 0.2126 * r + 0.7152 * g + 0.0722 * b;
  const out = (f.grey ? [grey, grey, grey] : [r, g, b]).map((c) => {
    const x = ((c - 0.5) * f.contrast + 0.5) * f.brightness;
    return Math.round(Math.min(1, Math.max(0, x)) * 255);
  });
  return [out[0], out[1], out[2], 1];
}

it('reads the tile filters from LocationMap.css', () => {
  expect(dim).toBeGreaterThan(0.5);
  expect(dim).toBeLessThan(1);
  expect(muted).toHaveLength(2);
  for (const m of muted) {
    expect(m.contrast).toBeGreaterThan(0.5);
    expect(m.brightness).toBeGreaterThan(0.5);
  }
});

describe.each(['light', 'dark'] as const)('location map, %s theme', (theme) => {
  const trail = resolve(themes[theme], 'map-trail');
  const halo = resolve(themes[theme], 'map-halo');
  const latest = resolve(themes[theme], 'map-latest');

  it.each(['standard', 'muted'] as const)('the fixes reach 3:1 on every %s tile fill, even without their edge', (base) => {
    const low = Object.entries(TILES)
      .map(([name, v]) => {
        const tile = filtered(v, FILTERS[theme][base]);
        return { name, tile: hex(tile), ratio: ratio(trail, tile) };
      })
      .filter((t) => t.ratio < 3)
      .map((t) => `${t.name} ${t.tile}: ${t.ratio.toFixed(2)}:1`);
    expect(low).toEqual([]);
  });

  it('the fixes reach 3:1 on their white edge, and so does the latest ring between its white', () => {
    expect(ratio(trail, halo)).toBeGreaterThanOrEqual(3);
    expect(ratio(latest, halo)).toBeGreaterThanOrEqual(3);
  });
});
