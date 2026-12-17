// The icons plugins get from @mdmesh/console keep what plugins pass meaning what it meant in 0.6. A plugin's
// strokeWidth is in units of the grid each icon was drawn on in 0.6.4 (GRID_0_6) and scales with the icon, so the
// line it draws is strokeWidth × size ÷ grid px, whatever grid the icon is drawn on now.
import { describe, expect, it } from 'vitest';
import type { ComponentType } from 'react';
import * as sdk from '@mdmesh/console';
import * as icons from '../ui/icons';
import type { IconProps } from '../ui/icons';
import { render } from '../test/render';

/** Each icon's viewBox width in 0.6.4 (web/src/ui/icons.tsx at v0.6.4). An icon added later has no 0.6 meaning: 24. */
const GRID_0_6: Record<string, number> = {
  IconMenu: 16, IconSun: 16, IconOverview: 18, IconDevices: 18, IconConfigurations: 18, IconApps: 18, IconEnroll: 18,
  IconSettings: 24, IconMoon: 16, IconSignOut: 16, IconPlus: 16, IconCheck: 16, IconFilter: 16, IconSearch: 16,
  IconSync: 16, IconMore: 16, IconPlay: 16, IconSliders: 16, IconTrash: 16, IconFactoryReset: 16, IconKey: 16,
  IconPencil: 14, IconCopy: 16, IconLock: 16, IconLockSmall: 16, IconClose: 12, IconChevronDown: 12, IconEye: 16,
  IconEyeOff: 16, IconDownload: 16, IconUpload: 16, IconTable: 16, IconCards: 16, IconWarning: 18, IconInfo: 16,
  IconShield: 16, IconClock: 16, IconCheckSmall: 12, IconCrossSmall: 12, IconDashSmall: 12, IconControl: 16,
  IconPulse: 16, IconHistory: 16, IconPin: 16, IconAlert: 16, IconScreenMessage: 16, IconRing: 16, IconStopRing: 16,
  IconEnterKiosk: 16, IconExitKiosk: 16, IconPower: 16, IconNetwork: 16, IconBattery: 16, IconLibrary: 16,
  IconAndroid: 16,
};

/** The icons 0.6.4 drew filled and unstroked (`stroke: 'none'`), where a strokeWidth drew nothing. */
const UNSTROKED_0_6 = new Set(['IconMore']);

/** The icons the SDK exports, by name. */
const sdkIcons = Object.entries(sdk)
  .filter(([name, value]) => (icons as Record<string, unknown>)[name] === value)
  .map(([name, value]) => [name, value as ComponentType<IconProps>] as const);

/** What a rendered icon draws: its box, the line in px of the box, and whether the line keeps one width at any size. */
function drawn(Icon: ComponentType<IconProps>, props: IconProps) {
  const svg = render(<Icon {...props} />).container.querySelector('svg')!;
  const size = Number(svg.getAttribute('width'));
  const grid = Number(svg.getAttribute('viewBox')!.split(' ')[2]);
  const width = svg.style.strokeWidth || svg.getAttribute('stroke-width');
  return {
    size,
    linePx: width === null ? null : Math.round(((parseFloat(width) * size) / grid) * 1000) / 1000,
    fixedLine: svg.classList.contains('v2-icon'),
    classes: svg.getAttribute('class'),
    stroked: svg.getAttribute('stroke') !== 'none' && [...svg.querySelectorAll('*')].every((el) => el.getAttribute('stroke') !== 'none'),
  };
}

describe('@mdmesh/console icons', () => {
  it('exports only icons that have a 0.6 grid on record', () => {
    expect(sdkIcons.length).toBeGreaterThan(0);
    expect(sdkIcons.map(([name]) => name).filter((name) => !(name in GRID_0_6))).toEqual([]);
  });

  it.each(sdkIcons.map(([name, Icon]) => ({ name, Icon })))(
    "$name draws a plugin's strokeWidth as 0.6 did",
    ({ name, Icon }) => {
      const grid = GRID_0_6[name];
      for (const strokeWidth of [2, '1.5', '1.5px']) {
        expect(drawn(Icon, { size: 20, strokeWidth })).toMatchObject({
          size: 20,
          linePx: Math.round(((parseFloat(String(strokeWidth)) * 20) / grid) * 1000) / 1000,
          fixedLine: false,
        });
      }
      expect(drawn(Icon, { size: 24, style: { strokeWidth: 2 } })).toMatchObject({
        linePx: Math.round(((2 * 24) / grid) * 1000) / 1000,
        fixedLine: false,
      });
    },
  );

  it.each(sdkIcons.map(([name, Icon]) => ({ name, Icon })))(
    '$name is stroked only if 0.6.4 stroked it, so a strokeWidth draws a line only where it did',
    ({ name, Icon }) => {
      expect(drawn(Icon, { size: 20, strokeWidth: 2 }).stroked).toBe(!UNSTROKED_0_6.has(name));
    },
  );

  it('passes a strokeWidth it cannot convert (a percentage) through unchanged', () => {
    const svg = render(<icons.IconPlus strokeWidth="10%" />).container.querySelector('svg')!;
    expect(svg.getAttribute('stroke-width')).toBe('10%');
    expect(svg.classList.contains('v2-icon')).toBe(false);
  });

  // A change here means a plugin's icons draw differently. Keep 0.6's meaning for what plugins pass; only the
  // console's own look (no strokeWidth given) may change freely, and that isn't recorded here.
  it('matches the plugin contract snapshot (sdk/surface.icons.txt)', async () => {
    const lines = sdkIcons.map(([name, Icon]) => {
      const bare = drawn(Icon, {});
      const given = drawn(Icon, { size: 20, strokeWidth: 2, className: 'plugin' });
      const line = given.stroked ? `${given.linePx}px line, scales with size` : 'no line (filled)';
      return `${name} default ${bare.size}px; size 20 strokeWidth 2 -> ${line}, class "${given.classes}"`;
    });
    const header = [
      '# @mdmesh/console icons as plugins use them: each default size, and the line a strokeWidth draws. Generated by',
      '# sdk/icons.test.tsx: `npm test -- -u` rewrites it. A changed line changes what plugins draw.',
    ];
    await expect([...header, ...lines].join('\n') + '\n').toMatchFileSnapshot('./surface.icons.txt');
  });
});
