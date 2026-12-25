import { useEffect, useRef } from 'react';
import { defineMessages, FormattedMessage, useIntl } from 'react-intl';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import { cx } from './cx';
import './LocationMap.css';
import type { LocationFix } from '../api/deviceLocations';
import { fmtCoords, fmtDateTime } from './format';

/**
 * The console's icons (icons.tsx) as markup, for the controls Leaflet draws itself: IconPlus, its minus, and
 * IconClose, same box, class and paths (LocationMap.test.tsx keeps them in step).
 */
const svg = (size: number, paths: string[]) =>
  `<svg width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-linecap="round" ` +
  `stroke-linejoin="round" aria-hidden="true" focusable="false" class="v2-icon">` +
  paths.map((d) => `<path d="${d}"></path>`).join('') +
  '</svg>';
export const MAP_ICONS = {
  zoomIn: svg(15, ['M5 12h14', 'M12 5v14']),
  zoomOut: svg(15, ['M5 12h14']),
  close: svg(16, ['M18 6 6 18', 'm6 6 12 12']),
};

/** The gap between an opened popup and the map's edges, and under the zoom buttons (px). */
const POPUP_GAP = 5;

/**
 * A fix's popup: the console's popover, no tip, a few px off its marker. The map pans until it is in view and below the
 * zoom buttons, which would cover its text. LocationMap.css keeps it no wider than the map.
 */
function popupOptions(map: L.Map): L.PopupOptions {
  const zoom = map.getContainer().querySelector<HTMLElement>('.leaflet-control-zoom');
  const top = zoom ? zoom.offsetTop + zoom.offsetHeight : 0;
  return { offset: [0, 12], closeButton: true, autoPanPadding: [POPUP_GAP, POPUP_GAP], autoPanPaddingTopLeft: [POPUP_GAP, top + POPUP_GAP] };
}

const timeMessages = defineMessages<{ latestAt: { time: string }; oldestAt: { time: string } }>({
  latestAt: { id: 'device.locationMap.latestAt', defaultMessage: 'Latest {time}' },
  oldestAt: { id: 'device.locationMap.oldestAt', defaultMessage: 'Oldest {time}' },
});
const messages = defineMessages({
  keyLatest: { id: 'device.locationMap.keyLatest', defaultMessage: 'Latest' },
  keyAccuracy: { id: 'device.locationMap.keyAccuracy', defaultMessage: 'Accuracy' },
  keyEarlier: { id: 'device.locationMap.keyEarlier', defaultMessage: 'Earlier fixes' },
});

/** The time beside the latest and the oldest fix: always shown, on the side with room. */
const TIME_TIP: L.TooltipOptions = { permanent: true, className: 'v2-locmap__time' };

/** A text-only popup body (never parsed as HTML). */
function popupText(text: string): HTMLElement {
  const el = document.createElement('span');
  el.textContent = text;
  return el;
}

/** A fix's popup: which end it is (if one), when, how accurate, from which provider, and where. */
function popupFor(f: LocationFix, role?: string): HTMLElement {
  return popupText(
    (role ? `${role} · ` : '') +
      fmtDateTime(f.capturedAt) +
      (f.accuracy != null ? ` · ±${Math.round(f.accuracy)} m` : '') +
      (f.provider ? ` · ${f.provider}` : '') +
      ` · ${fmtCoords(f)}`,
  );
}

/** A fix's time on the map: the time alone for a fix from today, with the day for an older one. */
function timeLabel(ms: number): string {
  const d = new Date(ms);
  const today = d.toDateString() === new Date().toDateString();
  return d.toLocaleString(undefined, {
    ...(today ? {} : { month: 'short', day: 'numeric' }),
    hour: '2-digit',
    minute: '2-digit',
  });
}

/** A map and what is drawn on it (LocationMap's mapRef). */
interface MapState {
  map: L.Map;
  /** The fixes and their connector. */
  layer: L.LayerGroup;
  /** The fixes drawn last (count and newest), and the fitKey the view was last fitted for (null: never fitted). */
  drawn: string | null;
  fitted: { key: string | number | undefined } | null;
}

/**
 * Leaflet + OpenStreetMap breadcrumb map. Not in the barrel (it pulls in Leaflet): import it from '../ui/LocationMap'.
 * `fixes` are newest-first as the API returns them. Every fix is a dot at every zoom, joined oldest to newest by a
 * dashed line on a white casing; the latest is a ring over its accuracy circle, and the latest and the oldest carry
 * their times. Every mark opens a popup, and a key under the map says what they are. The marks keep 3:1 on any tile
 * (mapContrast.test.ts); their colours are set by the CSS (tokens). SVG markers only: no image assets.
 *
 * `muted` greys the tiles so the fixes lead; off, the tiles keep OpenStreetMap's colours. The map fits the fixes on its
 * first draw and when `fitKey` changes (the time range); a reload that brings new fixes redraws them but keeps the
 * user's pan and zoom, and one that brings the same fixes (same count, same newest) changes nothing. `className` goes
 * on the outer box (the map and its key).
 */
export function LocationMap({
  fixes,
  label,
  className,
  fitKey,
  muted = false,
}: {
  fixes: LocationFix[];
  label: string;
  className?: string;
  fitKey?: string | number;
  muted?: boolean;
}) {
  const intl = useIntl();
  const elRef = useRef<HTMLDivElement>(null);
  /**
   * The map and everything drawn on it, made and dropped together: a map made again (StrictMode runs effects twice,
   * a remount keeps refs) starts with nothing drawn and nothing fitted.
   */
  const mapRef = useRef<MapState | null>(null);

  useEffect(() => {
    const el = elRef.current;
    if (!el) return;
    if (!mapRef.current) {
      const map = L.map(el, { worldCopyJump: true, zoomControl: false });
      // Zoom in and out as the console's icon buttons, with its plus and minus icons (LocationMap.css).
      L.control
        .zoom({
          zoomInText: MAP_ICONS.zoomIn,
          zoomOutText: MAP_ICONS.zoomOut,
          zoomInTitle: 'Zoom in',
          zoomOutTitle: 'Zoom out',
        })
        .addTo(map);
      // The credit OpenStreetMap's licence asks for, linked to its copyright page; no Leaflet prefix (or its flag).
      map.attributionControl.setPrefix(false);
      // A popup's close button: the console's close icon in place of Leaflet's "×".
      map.on('popupopen', (e) => {
        const close = e.popup.getElement()?.querySelector<HTMLElement>('.leaflet-popup-close-button');
        if (close && !close.querySelector('svg')) close.innerHTML = MAP_ICONS.close;
      });
      L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
        maxZoom: 19,
        attribution:
          '© <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener noreferrer">' +
          'OpenStreetMap</a> contributors',
        // The edge sends Referrer-Policy: same-origin, so tiles would go without a Referer, which OpenStreetMap's
        // tile policy requires. Send the origin only (never the console path), as browsers do by default.
        referrerPolicy: 'strict-origin-when-cross-origin',
      }).addTo(map);
      // Over the connector (overlayPane, 400), under the popups: the fixes, the latest on top.
      map.createPane('v2-trail-ends').style.zIndex = '460';
      mapRef.current = { map, layer: L.layerGroup().addTo(map), drawn: null, fitted: null };
    }
    const state = mapRef.current;
    const { map, layer } = state;
    const drawn = `${fixes.length}:${fixes[0]?.id ?? ''}:${fixes[0]?.capturedAt ?? ''}`;
    const fit = !state.fitted || state.fitted.key !== fitKey;
    if (drawn === state.drawn && !fit) return;
    state.drawn = drawn;
    layer.clearLayers();

    if (!fixes.length) {
      map.setView([20, 0], 2);
      state.fitted = null;
      return;
    }
    const chrono = [...fixes].reverse();
    const pts = chrono.map((f) => L.latLng(f.lat, f.lon));
    const latest = fixes[0];
    const line = { interactive: false, lineCap: 'round', lineJoin: 'round', opacity: 1 } as const;
    L.polyline(pts, { ...line, className: 'v2-locmap__halo', weight: 5 }).addTo(layer);
    L.polyline(pts, { ...line, className: 'v2-locmap__line', weight: 2, dashArray: '2 6' }).addTo(layer);
    if (latest.accuracy != null && latest.accuracy > 0) {
      L.circle(pts[pts.length - 1], { radius: latest.accuracy, className: 'v2-locmap__acc', weight: 1, interactive: false })
        .addTo(layer);
    }
    // A popup is a DOM node, not a string: Leaflet renders popup strings as HTML, and `provider` comes from the device.
    const dot = { pane: 'v2-trail-ends', fillOpacity: 1 };
    const popup = popupOptions(map);
    // The two times point away from each other, so they don't cover one another when a device has hardly moved.
    const latestAbove = latest.lat >= chrono[0].lat;
    for (let i = 0; i < chrono.length - 1; i++) {
      const m = L.circleMarker(pts[i], { ...dot, className: 'v2-locmap__point', radius: 4, weight: 1.5 })
        .bindPopup(popupFor(chrono[i], i === 0 ? 'Oldest' : undefined), popup)
        .addTo(layer);
      if (i === 0) m.bindTooltip(intl.formatMessage(timeMessages.oldestAt, { time: timeLabel(chrono[0].capturedAt) }), { ...TIME_TIP, direction: latestAbove ? 'bottom' : 'top' });
    }
    // The latest: a ring with a white casing, so it keeps 3:1 on any tile, its accuracy circle included.
    L.circleMarker(pts[pts.length - 1], { ...dot, className: 'v2-locmap__casing', radius: 9, weight: 7, interactive: false })
      .addTo(layer);
    L.circleMarker(pts[pts.length - 1], { ...dot, className: 'v2-locmap__latest', radius: 9, weight: 3 })
      .bindPopup(popupFor(latest, 'Latest'), popup)
      .bindTooltip(intl.formatMessage(timeMessages.latestAt, { time: timeLabel(latest.capturedAt) }), { ...TIME_TIP, direction: latestAbove ? 'top' : 'bottom', className: 'v2-locmap__time v2-locmap__time--latest' })
      .addTo(layer);
    if (fit) {
      state.fitted = { key: fitKey };
      // Not animated: the view is final at once. Room around the fixes for the time labels.
      map.fitBounds(L.latLngBounds(pts), { padding: [48, 48], maxZoom: 17, animate: false });
    }
    // The container is sized by layout after first paint; recompute so the tiles fill it.
    const t = setTimeout(() => map.invalidateSize(), 0);
    return () => clearTimeout(t);
  }, [fixes, fitKey, intl]);

  useEffect(
    () => () => {
      mapRef.current?.map.remove();
      mapRef.current = null;
    },
    [],
  );

  const trail = fixes.length > 1;
  const accuracy = fixes[0]?.accuracy != null && fixes[0].accuracy > 0;
  return (
    <div className={cx('v2-locmap-wrap', muted && 'v2-locmap-wrap--muted', className)}>
      <div ref={elRef} className="v2-locmap" role="region" aria-label={label} />
      {/* What the marks mean (each fix's time and accuracy are in its popup and in the list). */}
      <ul className="v2-locmap-key" aria-label="Map key">
        {/* Swatches on the console's 16 px icon grid, drawn as the marks on the map. */}
        <li>
          <svg className="v2-locmap-key__swatch" viewBox="0 0 16 16" width="16" height="16" aria-hidden="true">
            <circle className="v2-locmap-key__latest" cx="8" cy="8" r="5" />
          </svg>
          <FormattedMessage {...messages.keyLatest} />
        </li>
        {accuracy ? (
          <li>
            <svg className="v2-locmap-key__swatch" viewBox="0 0 16 16" width="16" height="16" aria-hidden="true">
              <circle className="v2-locmap-key__acc" cx="8" cy="8" r="6.5" />
            </svg>
            <FormattedMessage {...messages.keyAccuracy} />
          </li>
        ) : null}
        {trail ? (
          <li>
            <svg className="v2-locmap-key__swatch" viewBox="0 0 16 16" width="16" height="16" aria-hidden="true">
              <path className="v2-locmap-key__line" d="M1 8h14" />
              <circle className="v2-locmap-key__point" cx="8" cy="8" r="3" />
            </svg>
            <FormattedMessage {...messages.keyEarlier} />
          </li>
        ) : null}
      </ul>
    </div>
  );
}
