// The location map keeps the user's view across reloads: it fits the path on its first draw and on a new time range
// only; the same fixes again change nothing, and new ones redraw the path in place.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import L from 'leaflet';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { ReactElement } from 'react';
import { IconClose, IconPlus } from './icons';
import { LocationMap, MAP_ICONS } from './LocationMap';
import { applyCssAt } from '../test/cssAt';
import { render } from '../test/render';

const fix = (id: number, lat: number, lon: number) => ({ id, lat, lon, capturedAt: 1_700_000_000_000 + id * 60_000 });
const FIXES = [fix(3, 37.78, -122.42), fix(2, 37.77, -122.41), fix(1, 37.76, -122.4)];

afterEach(() => vi.restoreAllMocks());

describe('LocationMap', () => {
  it('fits once, keeps the view on reloads, and fits again for a new range', () => {
    const fitBounds = vi.spyOn(L.Map.prototype, 'fitBounds');
    const { rerender, container } = render(<LocationMap fixes={FIXES} fitKey={0} label="Map" />);
    expect(fitBounds).toHaveBeenCalledTimes(1);
    const line = () => container.querySelector('.v2-locmap__line');
    const first = line();
    expect(first).not.toBeNull();

    // The same fixes in a new array (a poll, a device state report): nothing is redrawn.
    rerender(<LocationMap fixes={FIXES.map((f) => ({ ...f }))} fitKey={0} label="Map" />);
    expect(fitBounds).toHaveBeenCalledTimes(1);
    expect(line()).toBe(first);

    // A new fix: the path is redrawn, the view stays.
    rerender(<LocationMap fixes={[fix(4, 37.79, -122.43), ...FIXES]} fitKey={0} label="Map" />);
    expect(fitBounds).toHaveBeenCalledTimes(1);
    expect(line()).not.toBe(first);

    // Another range: fitted to it.
    rerender(<LocationMap fixes={FIXES.slice(0, 2)} fitKey={24} label="Map" />);
    expect(fitBounds).toHaveBeenCalledTimes(2);
  });

  it('puts the latest and the oldest time on opposite sides of their marks, also when the device never moved', () => {
    const sides = (fixes: typeof FIXES) => {
      const { container, unmount } = render(<LocationMap fixes={fixes} label="Map" />);
      const tips = [...container.querySelectorAll('.v2-locmap__time')];
      const side = (latest: boolean) =>
        tips.find((t) => t.classList.contains('v2-locmap__time--latest') === latest)!.className.match(/leaflet-tooltip-(\w+)/)![1];
      const out = { latest: side(true), oldest: side(false) };
      unmount();
      return out;
    };
    expect(sides([fix(2, 37.77, -122.41), fix(1, 37.77, -122.41)])).toEqual({ latest: 'top', oldest: 'bottom' });
    // Outward, off the path between them: the northern one above, the southern one below.
    expect(sides(FIXES)).toEqual({ latest: 'top', oldest: 'bottom' });
    expect(sides([fix(2, 37.76, -122.41), fix(1, 37.78, -122.41)])).toEqual({ latest: 'bottom', oldest: 'top' });
  });

  it('draws its view and path under StrictMode (effects run, clean up and run again on one set of refs)', () => {
    const fitBounds = vi.spyOn(L.Map.prototype, 'fitBounds');
    // StrictMode at the root, around the test's providers: as an element inside the wrapper it didn't run the
    // effects twice here.
    const { container } = render(<LocationMap fixes={FIXES} fitKey={0} label="Map" />, { reactStrictMode: true });
    // The map left standing is the second one: it has its own view and path.
    const maps = fitBounds.mock.contexts;
    expect(maps[maps.length - 1]).not.toBe(maps[0]);
    expect(container.querySelectorAll('.leaflet-container')).toHaveLength(1);
    expect(container.querySelector('.v2-locmap__line')).not.toBeNull();
    expect(container.querySelector('.v2-locmap__latest')).not.toBeNull();
  });

  it('draws its controls with the console’s icons, and credits OpenStreetMap without Leaflet’s prefix', () => {
    const { container } = render(<LocationMap fixes={FIXES} label="Map" />);
    const zoomIn = container.querySelector('a.leaflet-control-zoom-in')!;
    const zoomOut = container.querySelector('a.leaflet-control-zoom-out')!;
    expect(zoomIn.getAttribute('aria-label')).toBe('Zoom in');
    expect(zoomOut.getAttribute('aria-label')).toBe('Zoom out');
    const paths = (el: Element) => [...el.querySelectorAll('svg path')].map((p) => p.getAttribute('d'));
    expect(paths(zoomIn)).toEqual(['M5 12h14', 'M12 5v14']);
    expect(paths(zoomOut)).toEqual(['M5 12h14']);
    const credit = container.querySelector('.leaflet-control-attribution')!;
    expect(credit.textContent).toBe('© OpenStreetMap contributors');
    expect(credit.querySelector('a')?.getAttribute('href')).toBe('https://www.openstreetmap.org/copyright');
    expect(credit.querySelector('.leaflet-attribution-flag')).toBeNull();
  });

  it('keeps its icon markup in step with the console’s icon set', () => {
    const shape = (el: Element | null) => ({
      viewBox: el?.getAttribute('viewBox'),
      width: el?.getAttribute('width'),
      stroke: el?.getAttribute('stroke-width'),
      cap: el?.getAttribute('stroke-linecap'),
      join: el?.getAttribute('stroke-linejoin'),
      className: el?.getAttribute('class'),
      d: [...(el?.querySelectorAll('path') ?? [])].map((p) => p.getAttribute('d')),
    });
    const markup = (html: string) => {
      const box = document.createElement('div');
      box.innerHTML = html;
      return box.firstElementChild;
    };
    const rendered = (icon: ReactElement) => render(icon).container.firstElementChild;
    expect(shape(markup(MAP_ICONS.zoomIn))).toEqual(shape(rendered(<IconPlus />)));
    expect(shape(markup(MAP_ICONS.close))).toEqual(shape(rendered(<IconClose />)));
    // The minus is the plus without its upright, on the same grid and stroke.
    const plus = shape(rendered(<IconPlus />));
    expect(shape(markup(MAP_ICONS.zoomOut))).toEqual({ ...plus, d: plus.d.slice(0, 1) });
  });

  it('draws every fix as a dot at every zoom, the latest as a ring over its accuracy, and both ends’ times', () => {
    const fitBounds = vi.spyOn(L.Map.prototype, 'fitBounds');
    const fixes = [{ ...FIXES[0], accuracy: 25 }, ...FIXES.slice(1)];
    const { container } = render(<LocationMap fixes={fixes} fitKey={0} label="Map" />);
    const count = (sel: string) => container.querySelectorAll(sel).length;
    expect(count('.v2-locmap__point')).toBe(2);
    expect(count('.v2-locmap__latest')).toBe(1);
    expect(count('.v2-locmap__acc')).toBe(1);
    const times = [...container.querySelectorAll('.v2-locmap__time')].map((t) => t.textContent);
    expect(times).toHaveLength(2);
    expect(times.some((t) => t?.startsWith('Oldest '))).toBe(true);
    expect(times.some((t) => t?.startsWith('Latest '))).toBe(true);
    // Zoomed right out the fixes sit on one another, and every dot stays.
    const map = fitBounds.mock.contexts[0] as L.Map;
    map.setZoom(2, { animate: false });
    expect(count('.v2-locmap__point')).toBe(2);
    const key = [...container.querySelectorAll('ul[aria-label="Map key"] li')].map((li) => li.textContent);
    expect(key).toEqual(['Latest', 'Accuracy', 'Earlier fixes']);
  });

  it('gives an older fix’s coordinates in its popup', () => {
    const fitBounds = vi.spyOn(L.Map.prototype, 'fitBounds');
    const { container } = render(<LocationMap fixes={FIXES} fitKey={0} label="Map" />);
    const map = fitBounds.mock.contexts[0] as L.Map;
    const old = FIXES[FIXES.length - 1];
    map.eachLayer((l) => {
      if (l instanceof L.CircleMarker && l.getPopup() && l.getLatLng().equals([old.lat, old.lon])) l.openPopup();
    });
    const popup = container.querySelector('.leaflet-popup-content')?.textContent;
    expect(popup).toContain(`${old.lat.toFixed(5)}, ${old.lon.toFixed(5)}`);
  });

  // jsdom lays nothing out and has no container units: the device walk-through (scripts/shots/v2-parity/device-detail.mjs)
  // measures a real popup on narrow maps, and this keeps the two rules it rests on.
  it('keeps a popup no wider than the map, whatever width Leaflet gives it', () => {
    const sheet = applyCssAt(readFileSync(resolve(import.meta.dirname, 'LocationMap.css'), 'utf8'), 390);
    const rule = (selector: string) =>
      ([...sheet.sheet!.cssRules].find((r) => (r as CSSStyleRule).selectorText === selector) as CSSStyleRule).style;
    expect(rule('.v2 .v2-locmap').getPropertyValue('container-type')).toBe('inline-size');
    expect(rule('.v2 .v2-locmap .leaflet-popup-content').maxWidth).toMatch(/^calc\(100cqw - /);
    sheet.remove();
  });

  it('opens a popup below the zoom buttons, which would cover its text', () => {
    vi.spyOn(HTMLElement.prototype, 'offsetTop', 'get').mockImplementation(function (this: HTMLElement) {
      return this.matches('.leaflet-control-zoom') ? 12 : 0;
    });
    vi.spyOn(HTMLElement.prototype, 'offsetHeight', 'get').mockImplementation(function (this: HTMLElement) {
      return this.matches('.leaflet-control-zoom') ? 92 : 0;
    });
    const fitBounds = vi.spyOn(L.Map.prototype, 'fitBounds');
    render(<LocationMap fixes={FIXES} label="Map" />);
    const clear: number[] = [];
    (fitBounds.mock.contexts[0] as L.Map).eachLayer((l) => {
      const popup = l instanceof L.CircleMarker && l.getPopup();
      if (popup) clear.push(L.point(popup.options.autoPanPaddingTopLeft!).y);
    });
    expect(clear).toHaveLength(FIXES.length);
    for (const y of clear) expect(y).toBeGreaterThan(12 + 92);
  });

  it('leaves the accuracy out of the map and its key when the latest fix has none, and draws one fix alone', () => {
    const { container } = render(<LocationMap fixes={FIXES.slice(0, 1)} label="Map" />);
    expect(container.querySelector('.v2-locmap__acc')).toBeNull();
    expect(container.querySelectorAll('.v2-locmap__point')).toHaveLength(0);
    expect([...container.querySelectorAll('.v2-locmap__time')].map((t) => t.textContent?.split(' ')[0])).toEqual(['Latest']);
    const key = [...container.querySelectorAll('ul[aria-label="Map key"] li')].map((li) => li.textContent);
    expect(key).toEqual(['Latest']);
  });

  it('greys the tiles when muted', () => {
    const { container, rerender } = render(<LocationMap fixes={FIXES} label="Map" muted />);
    expect(container.firstElementChild!.classList.contains('v2-locmap-wrap--muted')).toBe(true);
    rerender(<LocationMap fixes={FIXES} label="Map" />);
    expect(container.firstElementChild!.classList.contains('v2-locmap-wrap--muted')).toBe(false);
  });

  it('puts className on the outer box, around the map and its key', () => {
    const { container } = render(<LocationMap fixes={FIXES} label="Map" className="x" />);
    const outer = container.firstElementChild!;
    expect(outer.classList.contains('x')).toBe(true);
    expect(outer.querySelector('[role=region]')).not.toBeNull();
    expect(outer.querySelector('ul[aria-label="Map key"]')).not.toBeNull();
  });
});
