// Icon set: Lucide's icons (https://lucide.dev, lucide-static 1.94.0), their SVG paths copied in. Every icon draws on
// Lucide's 24 grid with round caps and joins; `size` sets the rendered box, and the line is --icon-line wide at every
// size (tokens.css), so a 12px chevron and an 18px nav icon weigh the same as the text beside them. A strokeWidth a
// caller passes keeps its 0.6 meaning (onLucideGrid). Enroll is ours, drawn on the same grid.
//
// Lucide's licence, which its paths keep (docs/licenses/policy.md, "Code copied from elsewhere"):
//
//   ISC License
//
//   Copyright (c) 2026 Lucide Icons and Contributors
//
//   Permission to use, copy, modify, and/or distribute this software for any purpose with or without fee is hereby
//   granted, provided that the above copyright notice and this permission notice appear in all copies.
//
//   THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES WITH REGARD TO THIS SOFTWARE INCLUDING
//   ALL IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY SPECIAL,
//   DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS,
//   WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF OR IN CONNECTION WITH THE
//   USE OR PERFORMANCE OF THIS SOFTWARE.
//
//   Lucide's icons derived from the Feather project (here: check, chevron-down, circle-arrow-up (Feather's
//   arrow-up-circle), circle-help (Feather's help-circle), clock, corner-down-left, download, ellipsis (Feather's
//   more-horizontal), info, key, lock, log-in, log-out, minus,
//   moon, plus, power, search, smartphone, trash, triangle-alert (Feather's alert-triangle), upload, users, wrench
//   (Feather's tool), x) are also under the MIT License:
//
//   The MIT License (MIT)
//
//   Copyright (c) 2013-present Cole Bemis
//
//   Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
//   documentation files (the "Software"), to deal in the Software without restriction, including without limitation
//   the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and
//   to permit persons to whom the Software is furnished to do so, subject to the following conditions:
//
//   The above copyright notice and this permission notice shall be included in all copies or substantial portions of
//   the Software.
//
//   THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO
//   THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
//   AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF
//   CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS
//   IN THE SOFTWARE.
import type { ReactNode, SVGProps } from 'react';
import { cx } from './cx';

export interface IconProps extends Omit<SVGProps<SVGSVGElement>, 'children'> {
  /** Rendered width and height in px. */
  size?: number;
}

type StrokeWidth = SVGProps<SVGSVGElement>['strokeWidth'];

/**
 * A strokeWidth a caller passes keeps its meaning from 0.6: units of the grid the icon was drawn on then (`grid`),
 * scaling with the icon. Plugins pass it (sdk/), so their icons keep their line. Numbers and px lengths convert;
 * anything else (a percentage, a calc()) passes through unchanged.
 */
function onLucideGrid(width: StrokeWidth, grid: number): StrokeWidth {
  if (width === undefined) return undefined;
  const m = /^\s*(\d*\.?\d+)(px)?\s*$/.exec(String(width));
  return m ? (Number(m[1]) * 24) / grid : width;
}

/**
 * An icon on Lucide's 24 grid. Unless the caller sets strokeWidth, its line is --icon-line at every size (.v2-icon,
 * tokens.css); a caller's strokeWidth scales with the icon as it did in 0.6 (onLucideGrid).
 */
function lucide(defaultSize: number, body: ReactNode, grid = 16, extra: SVGProps<SVGSVGElement> = {}) {
  return function Icon({ size = defaultSize, ...rest }: IconProps) {
    const own = rest.strokeWidth === undefined && rest.style?.strokeWidth === undefined;
    return (
      <svg
        width={size}
        height={size}
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        strokeLinecap="round"
        strokeLinejoin="round"
        aria-hidden="true"
        focusable="false"
        {...extra}
        {...rest}
        strokeWidth={onLucideGrid(rest.strokeWidth, grid)}
        style={rest.style?.strokeWidth === undefined ? rest.style : { ...rest.style, strokeWidth: onLucideGrid(rest.style.strokeWidth, grid) }}
        className={cx(own && 'v2-icon', own && extra.className, rest.className)}
      >
        {body}
      </svg>
    );
  };
}

/* ---- mobile menu button, light-mode switch ---- */
/** Lucide `menu`. */
export const IconMenu = lucide(16, <>
  <path d="M4 5h16" />
  <path d="M4 12h16" />
  <path d="M4 19h16" />
</>);
/** Lucide `sun`. */
export const IconSun = lucide(16, <>
  <circle cx="12" cy="12" r="4" />
  <path d="M12 2v2" />
  <path d="M12 20v2" />
  <path d="m4.93 4.93 1.41 1.41" />
  <path d="m17.66 17.66 1.41 1.41" />
  <path d="M2 12h2" />
  <path d="M20 12h2" />
  <path d="m6.34 17.66-1.41 1.41" />
  <path d="m19.07 4.93-1.41 1.41" />
</>);

/* ---- navigation (sidebar) ---- */
/** Lucide `layout-grid`. */
export const IconOverview = lucide(18, <>
  <rect width="7" height="7" x="3" y="3" rx="1" />
  <rect width="7" height="7" x="14" y="3" rx="1" />
  <rect width="7" height="7" x="14" y="14" rx="1" />
  <rect width="7" height="7" x="3" y="14" rx="1" />
</>, 18);
/** Lucide `smartphone`. */
export const IconDevices = lucide(18, <>
  <rect x="6" y="2" width="12" height="20" rx="2" ry="2" />
  <path d="M12 18h.01" />
</>, 18);
/** Lucide `sliders-horizontal`. */
export const IconConfigurations = lucide(18, <>
  <path d="M10 5H3" />
  <path d="M12 19H3" />
  <path d="M14 3v4" />
  <path d="M16 17v4" />
  <path d="M21 12h-9" />
  <path d="M21 19h-5" />
  <path d="M21 5h-7" />
  <path d="M8 10v4" />
  <path d="M8 12H3" />
</>, 18);
/** Lucide `box`. */
export const IconApps = lucide(18, <>
  <path d="M21 8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16Z" />
  <path d="m3.3 7 8.7 5 8.7-5" />
  <path d="M12 22V12" />
</>, 18);
/** Enroll: 0.6's QR mark, three corner squares and two dots (ours, redrawn on Lucide's grid and line). */
export const IconEnroll = lucide(18, <>
  <rect width="7" height="7" x="3" y="3" rx="1" />
  <rect width="7" height="7" x="14" y="3" rx="1" />
  <rect width="7" height="7" x="3" y="14" rx="1" />
  <path d="M14 14h3v3h-3z" />
  <path d="M18 18h3v3h-3z" />
</>, 18);
/** Lucide `users`. */
export const IconUsers = lucide(18, <>
  <path d="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2" />
  <path d="M16 3.128a4 4 0 0 1 0 7.744" />
  <path d="M22 21v-2a4 4 0 0 0-3-3.87" />
  <circle cx="9" cy="7" r="4" />
</>, 18);
/** Lucide `settings`. */
export const IconSettings = lucide(18, <>
  <path d="M9.671 4.136a2.34 2.34 0 0 1 4.659 0 2.34 2.34 0 0 0 3.319 1.915 2.34 2.34 0 0 1 2.33 4.033 2.34 2.34 0 0 0 0 3.831 2.34 2.34 0 0 1-2.33 4.033 2.34 2.34 0 0 0-3.319 1.915 2.34 2.34 0 0 1-4.659 0 2.34 2.34 0 0 0-3.32-1.915 2.34 2.34 0 0 1-2.33-4.033 2.34 2.34 0 0 0 0-3.831A2.34 2.34 0 0 1 6.35 6.051a2.34 2.34 0 0 0 3.319-1.915" />
  <circle cx="12" cy="12" r="3" />
</>, 24);

/* ---- sidebar footer ---- */
/** Lucide `moon`. */
export const IconMoon = lucide(16, <path d="M20.985 12.486a9 9 0 1 1-9.473-9.472c.405-.022.617.46.402.803a6 6 0 0 0 8.268 8.268c.344-.215.825-.004.803.401" />);
/** Lucide `log-out`. */
export const IconSignOut = lucide(16, <>
  <path d="m16 17 5-5-5-5" />
  <path d="M21 12H9" />
  <path d="M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4" />
</>);

/* ---- actions ---- */
/** Lucide `plus`. */
export const IconPlus = lucide(15, <>
  <path d="M5 12h14" />
  <path d="M12 5v14" />
</>);
/** Lucide `check`. */
export const IconCheck = lucide(14, <path d="M20 6 9 17l-5-5" />);
/** Lucide `list-filter`. */
export const IconFilter = lucide(16, <>
  <path d="M2 5h20" />
  <path d="M6 12h12" />
  <path d="M9 19h6" />
</>);
/** Lucide `search`. */
export const IconSearch = lucide(15, <>
  <path d="m21 21-4.34-4.34" />
  <circle cx="11" cy="11" r="8" />
</>);
/** Lucide `refresh-cw`. */
export const IconSync = lucide(15, <>
  <path d="M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8" />
  <path d="M21 3v5h-5" />
  <path d="M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16" />
  <path d="M8 16H3v5" />
</>, 16, { className: 'v2-icon--sync' });
/**
 * Lucide `ellipsis` as filled dots (r 1 plus its 2-unit line), unstroked as in 0.6, so a strokeWidth doesn't grow
 * them.
 */
export const IconMore = lucide(15, <>
  <circle cx="12" cy="12" r="2" />
  <circle cx="19" cy="12" r="2" />
  <circle cx="5" cy="12" r="2" />
</>, 16, { fill: 'currentColor', stroke: 'none' });
/** Lucide `play`. */
export const IconPlay = lucide(15, <path d="M5 5a2 2 0 0 1 3.008-1.728l11.997 6.998a2 2 0 0 1 .003 3.458l-12 7A2 2 0 0 1 5 19z" />);
/** Lucide `sliders-horizontal`. */
export const IconSliders = lucide(15, <>
  <path d="M10 5H3" />
  <path d="M12 19H3" />
  <path d="M14 3v4" />
  <path d="M16 17v4" />
  <path d="M21 12h-9" />
  <path d="M21 19h-5" />
  <path d="M21 5h-7" />
  <path d="M8 10v4" />
  <path d="M8 12H3" />
</>);
/** Lucide `trash`. */
export const IconTrash = lucide(15, <>
  <path d="M10 11v6" />
  <path d="M14 11v6" />
  <path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6" />
  <path d="M3 6h18" />
  <path d="M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2" />
</>);
/** Lucide `brush-cleaning`: a wipe, so a reset doesn't look like Delete's bin. */
export const IconFactoryReset = lucide(16, <>
  <path d="m16 22-1-4" />
  <path d="M19 14a1 1 0 0 0 1-1v-1a2 2 0 0 0-2-2h-3a1 1 0 0 1-1-1V4a2 2 0 0 0-4 0v5a1 1 0 0 1-1 1H6a2 2 0 0 0-2 2v1a1 1 0 0 0 1 1" />
  <path d="M19 14H5l-1.973 6.767A1 1 0 0 0 4 22h16a1 1 0 0 0 .973-1.233z" />
  <path d="m8 22 1-4" />
</>);
/** Lucide `key`. */
export const IconKey = lucide(16, <>
  <path d="m2 21 9.6-9.6" />
  <path d="m7.5 15.5 2.3 2.3a1 1 0 0 1 0 1.4l-2.1 2.1a1 1 0 0 1-1.4 0L4 19" />
  <circle cx="15.5" cy="7.5" r="5.5" />
</>);
/** Lucide `pencil`. */
export const IconPencil = lucide(13, <>
  <path d="M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497z" />
  <path d="m15 5 4 4" />
</>, 14);
/** Lucide `copy`. */
export const IconCopy = lucide(14, <>
  <rect width="14" height="14" x="8" y="8" rx="2" ry="2" />
  <path d="M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2" />
</>);
/** Lucide `lock`. */
export const IconLock = lucide(15, <>
  <rect width="18" height="11" x="3" y="11" rx="2" ry="2" />
  <path d="M7 11V7a5 5 0 0 1 10 0v4" />
</>);
/** Lucide `lock`. */
export const IconLockSmall = lucide(11, <>
  <rect width="18" height="11" x="3" y="11" rx="2" ry="2" />
  <path d="M7 11V7a5 5 0 0 1 10 0v4" />
</>);
/** Lucide `x`. */
export const IconClose = lucide(16, <>
  <path d="M18 6 6 18" />
  <path d="m6 6 12 12" />
</>, 12);
/** Lucide `corner-down-left`: crisp return keycap glyph (IBM Plex Mono omits U+21B5). */
export const IconEnter = lucide(12, <>
  <path d="M20 4v7a4 4 0 0 1-4 4H4" />
  <path d="m9 10-5 5 5 5" />
</>, 24);
/** Lucide `circle-help`: quiet `?` info trigger beside field labels. */
export const IconHelp = lucide(14, <>
  <circle cx="12" cy="12" r="10" />
  <path d="M9.09 9a3 3 0 0 1 5.83 1c0 2-3 3-3 3" />
  <path d="M12 17h.01" />
</>, 24);
/** Lucide `chevron-down`. */
export const IconChevronDown = lucide(12, <path d="m6 9 6 6 6-6" />, 12);
/** Lucide `chevrons-up-down`. */
export const IconChevronsUpDown = lucide(16, <>
  <path d="m7 15 5 5 5-5" />
  <path d="m7 9 5-5 5 5" />
</>, 24);
/** Lucide `eye`. */
export const IconEye = lucide(15, <>
  <path d="M2.062 12.348a1 1 0 0 1 0-.696 10.75 10.75 0 0 1 19.876 0 1 1 0 0 1 0 .696 10.75 10.75 0 0 1-19.876 0" />
  <circle cx="12" cy="12" r="3" />
</>);
/** Lucide `eye-off`. */
export const IconEyeOff = lucide(15, <>
  <path d="M10.733 5.076a10.744 10.744 0 0 1 11.205 6.575 1 1 0 0 1 0 .696 10.8 10.8 0 0 1-1.444 2.49" />
  <path d="M14.084 14.158a3 3 0 0 1-4.242-4.242" />
  <path d="M17.479 17.499a10.75 10.75 0 0 1-15.417-5.151 1 1 0 0 1 0-.696 10.75 10.75 0 0 1 4.446-5.143" />
  <path d="m2 2 20 20" />
</>);
/** Lucide `download`. */
export const IconDownload = lucide(14, <>
  <path d="M12 15V3" />
  <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4" />
  <path d="m7 10 5 5 5-5" />
</>);
/** Lucide `upload`. */
export const IconUpload = lucide(15, <>
  <path d="M12 3v12" />
  <path d="m17 8-5-5-5 5" />
  <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4" />
</>);

/* ---- views ---- */
/** Lucide `rows-3`. */
export const IconTable = lucide(15, <>
  <rect width="18" height="18" x="3" y="3" rx="2" />
  <path d="M21 9H3" />
  <path d="M21 15H3" />
</>);
/** Lucide `gallery-vertical-end`. */
export const IconCards = lucide(15, <>
  <path d="M7 2h10" />
  <path d="M5 6h14" />
  <rect width="18" height="12" x="3" y="10" rx="2" />
</>);

/* ---- status / notices ---- */
/** Lucide `triangle-alert`. */
export const IconWarning = lucide(17, <>
  <path d="m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3" />
  <path d="M12 9v4" />
  <path d="M12 17h.01" />
</>, 18);
/** Lucide `info`. */
export const IconInfo = lucide(15, <>
  <circle cx="12" cy="12" r="10" />
  <path d="M12 16v-4" />
  <path d="M12 8h.01" />
</>);
/** Lucide `shield-alert`. */
export const IconShield = lucide(16, <>
  <path d="M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z" />
  <path d="M12 8v4" />
  <path d="M12 16h.01" />
</>);
/** Lucide `clock`. */
export const IconClock = lucide(16, <>
  <circle cx="12" cy="12" r="10" />
  <path d="M12 6v6l4 2" />
</>);
/** Lucide `check`. */
export const IconCheckSmall = lucide(10, <path d="M20 6 9 17l-5-5" />, 12);
/** Lucide `x`. */
export const IconCrossSmall = lucide(12, <>
  <path d="M18 6 6 18" />
  <path d="m6 6 12 12" />
</>, 12);
/** Lucide `minus`. */
export const IconDashSmall = lucide(12, <path d="M5 12h14" />, 12);

/* ---- device detail: tabs and remote actions ---- */
/** Lucide `sliders-vertical`. */
export const IconControl = lucide(15, <>
  <path d="M10 8h4" />
  <path d="M12 21v-9" />
  <path d="M12 8V3" />
  <path d="M17 16h4" />
  <path d="M19 12V3" />
  <path d="M19 21v-5" />
  <path d="M3 14h4" />
  <path d="M5 10V3" />
  <path d="M5 21v-7" />
</>);
/** Lucide `activity`. */
export const IconPulse = lucide(15, <path d="M22 12h-2.48a2 2 0 0 0-1.93 1.46l-2.35 8.36a.25.25 0 0 1-.48 0L9.24 2.18a.25.25 0 0 0-.48 0l-2.35 8.36A2 2 0 0 1 4.49 12H2" />);
/** Lucide `history`. */
export const IconHistory = lucide(15, <>
  <path d="M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8" />
  <path d="M3 3v5h5" />
  <path d="M12 7v5l4 2" />
</>);
/** Lucide `map-pin`. */
export const IconPin = lucide(15, <>
  <path d="M20 10c0 4.993-5.539 10.193-7.399 11.799a1 1 0 0 1-1.202 0C9.539 20.193 4 14.993 4 10a8 8 0 0 1 16 0" />
  <circle cx="12" cy="10" r="3" />
</>);
/** Lucide `triangle-alert`. */
export const IconAlert = lucide(16, <>
  <path d="m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3" />
  <path d="M12 9v4" />
  <path d="M12 17h.01" />
</>);
/** Lucide `message-square-text`. */
export const IconScreenMessage = lucide(16, <>
  <path d="M22 17a2 2 0 0 1-2 2H6.828a2 2 0 0 0-1.414.586l-2.202 2.202A.71.71 0 0 1 2 21.286V5a2 2 0 0 1 2-2h16a2 2 0 0 1 2 2z" />
  <path d="M7 11h10" />
  <path d="M7 15h6" />
  <path d="M7 7h8" />
</>);
/** Lucide `bell-ring`. */
export const IconRing = lucide(16, <>
  <path d="M10.268 21a2 2 0 0 0 3.464 0" />
  <path d="M22 8c0-2.3-.8-4.3-2-6" />
  <path d="M3.262 15.326A1 1 0 0 0 4 17h16a1 1 0 0 0 .74-1.673C19.41 13.956 18 12.499 18 8A6 6 0 0 0 6 8c0 4.499-1.411 5.956-2.738 7.326" />
  <path d="M4 2C2.8 3.7 2 5.7 2 8" />
</>);
/** Lucide `bell-off`. */
export const IconStopRing = lucide(16, <>
  <path d="M10.268 21a2 2 0 0 0 3.464 0" />
  <path d="M17 17H4a1 1 0 0 1-.74-1.673C4.59 13.956 6 12.499 6 8a6 6 0 0 1 .258-1.742" />
  <path d="m2 2 20 20" />
  <path d="M8.668 3.01A6 6 0 0 1 18 8c0 2.687.77 4.653 1.707 6.05" />
</>);
/** Lucide `log-in`. */
export const IconEnterKiosk = lucide(16, <>
  <path d="m10 17 5-5-5-5" />
  <path d="M15 12H3" />
  <path d="M15 3h4a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2h-4" />
</>);
/** Lucide `log-out`. */
export const IconExitKiosk = lucide(16, <>
  <path d="m16 17 5-5-5-5" />
  <path d="M21 12H9" />
  <path d="M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4" />
</>);
/** Lucide `power`. */
export const IconPower = lucide(16, <>
  <path d="M12 2v10" />
  <path d="M18.4 6.6a9 9 0 1 1-12.77.04" />
</>);
/** Lucide `wifi`. */
export const IconNetwork = lucide(15, <>
  <path d="M12 20h.01" />
  <path d="M2 8.82a15 15 0 0 1 20 0" />
  <path d="M5 12.859a10 10 0 0 1 14 0" />
  <path d="M8.5 16.429a5 5 0 0 1 7 0" />
</>);
/** Lucide `battery`. */
export const IconBattery = lucide(15, <>
  <path d="M22 14v-4" />
  <rect x="2" y="6" width="16" height="12" rx="2" />
</>);

/* ---- apps sources ---- */
/** Lucide `library`. */
export const IconLibrary = lucide(15, <>
  <path d="m16 6 4 14" />
  <path d="M12 6v14" />
  <path d="M8 8v12" />
  <path d="M4 4v16" />
</>);
/** Lucide `store`. */
export const IconAndroid = lucide(15, <>
  <path d="M15 21v-5a1 1 0 0 0-1-1h-4a1 1 0 0 0-1 1v5" />
  <path d="M17.774 10.31a1.12 1.12 0 0 0-1.549 0 2.5 2.5 0 0 1-3.451 0 1.12 1.12 0 0 0-1.548 0 2.5 2.5 0 0 1-3.452 0 1.12 1.12 0 0 0-1.549 0 2.5 2.5 0 0 1-3.77-3.248l2.889-4.184A2 2 0 0 1 7 2h10a2 2 0 0 1 1.653.873l2.895 4.192a2.5 2.5 0 0 1-3.774 3.244" />
  <path d="M4 10.95V19a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-8.05" />
</>);

/* ---- the Update dialog's points (settings/UpdatesSection.tsx) ---- */
/** Lucide `hourglass`. */
export const IconHourglass = lucide(14, <>
  <path d="M5 22h14" />
  <path d="M5 2h14" />
  <path d="M17 22v-4.172a2 2 0 0 0-.586-1.414L12 12l-4.414 4.414A2 2 0 0 0 7 17.828V22" />
  <path d="M7 2v4.172a2 2 0 0 0 .586 1.414L12 12l4.414-4.414A2 2 0 0 0 17 6.172V2" />
</>, 24);
/** Lucide `database-backup`. */
export const IconDatabaseBackup = lucide(14, <>
  <ellipse cx="12" cy="5" rx="9" ry="3" />
  <path d="M3 12a9 3 0 0 0 5 2.69" />
  <path d="M21 9.3V5" />
  <path d="M3 5v14a9 3 0 0 0 6.47 2.88" />
  <path d="M12 12v4h4" />
  <path d="M13 20a5 5 0 0 0 9-3 4.5 4.5 0 0 0-4.5-4.5c-1.33 0-2.54.54-3.41 1.41L12 16" />
</>, 24);
/** Lucide `undo-2`. */
export const IconUndo = lucide(14, <>
  <path d="M9 14 4 9l5-5" />
  <path d="M4 9h10.5a5.5 5.5 0 0 1 5.5 5.5a5.5 5.5 0 0 1-5.5 5.5H11" />
</>, 24);

/* ---- the Agent rollout's stages (settings/RolloutSection.tsx; Everyone else is IconUsers, above) ---- */
/** The canary stage: Lucide `bird`. */
export const IconCanary = lucide(16, <>
  <path d="M16 7h.01" />
  <path d="M3.4 18H12a8 8 0 0 0 8-8V7a4 4 0 0 0-7.28-2.3L2 20" />
  <path d="m20 7 2 .5-2 .5" />
  <path d="M10 18v3" />
  <path d="M14 17.75V21" />
  <path d="M7 18a6 6 0 0 0 3.84-10.61" />
</>, 24);

/* ---- What's new's sections (whatsnew/NotesView.tsx; Security is IconShield, Heads-up IconAlert) ---- */
/** New: Lucide `sparkles`. */
export const IconSparkles = lucide(16, <>
  <path d="M11.017 2.814a1 1 0 0 1 1.966 0l1.051 5.558a2 2 0 0 0 1.594 1.594l5.558 1.051a1 1 0 0 1 0 1.966l-5.558 1.051a2 2 0 0 0-1.594 1.594l-1.051 5.558a1 1 0 0 1-1.966 0l-1.051-5.558a2 2 0 0 0-1.594-1.594l-5.558-1.051a1 1 0 0 1 0-1.966l5.558-1.051a2 2 0 0 0 1.594-1.594z" />
  <path d="M20 2v4" />
  <path d="M22 4h-4" />
  <circle cx="4" cy="20" r="2" />
</>, 24);
/** Fixes: Lucide `wrench`. */
export const IconWrench = lucide(16, <path d="M14.7 6.3a1 1 0 0 0 0 1.4l1.6 1.6a1 1 0 0 0 1.4 0l3.106-3.105c.32-.322.863-.22.983.218a6 6 0 0 1-8.259 7.057l-7.91 7.91a1 1 0 0 1-2.999-3l7.91-7.91a6 6 0 0 1 7.057-8.259c.438.12.54.662.219.984z" />, 24);
/** Upgrading: Lucide `circle-arrow-up`. */
export const IconCircleArrowUp = lucide(16, <>
  <circle cx="12" cy="12" r="10" />
  <path d="m16 12-4-4-4 4" />
  <path d="M12 16V8" />
</>, 24);
