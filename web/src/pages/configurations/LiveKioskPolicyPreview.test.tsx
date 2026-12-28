import { fireEvent, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { Configuration } from '../../api/configurations';
import { kioskColours } from '../../data/kioskScrim';
import { render } from '../../test/render';
import { LiveKioskPolicyPreview } from './LiveKioskPolicyPreview';

const DRAFT: Configuration = {
  id: 7,
  name: 'Warehouse',
  kioskMode: true,
  kioskExit: true,
  kioskHome: true,
  kioskRecents: true,
  kioskSystemInfo: true,
  kioskNotifications: true,
  kioskLockButtons: true,
  kioskLockVolume: true,
  extensions: {},
};

const COLOURS = kioskColours('#111827', '#f9fafb');
const APPS = ['Scanner', 'Inventory', 'Receiving', 'Shipping', 'Label Print', 'Checklists'];

function pxNum(v: string): number {
  const n = Number.parseFloat(v);
  expect(Number.isFinite(n), `expected numeric px for "${v}"`).toBe(true);
  return n;
}

describe('LiveKioskPolicyPreview geometry across all 4 device/orientation combinations', () => {
  it('keeps header, app labels, exit pill, and navbar collision-free and unclipped in every orientation', () => {
    const { container } = render(
      <LiveKioskPolicyPreview draft={DRAFT} colours={COLOURS} appNames={APPS} />,
    );

    const combinations: Array<{ name: string; select?: () => void }> = [
      { name: 'phone portrait' },
      { name: 'phone landscape', select: () => fireEvent.click(screen.getByRole('button', { name: 'Rotate' })) },
      { name: 'tablet landscape', select: () => fireEvent.click(screen.getByRole('radio', { name: 'Tablet' })) },
      { name: 'tablet portrait', select: () => fireEvent.click(screen.getByRole('button', { name: 'Rotate' })) },
    ];

    for (const combo of combinations) {
      combo.select?.();

      const status = container.querySelector<HTMLElement>('.v2-lk__statusbar')!;
      const nav = container.querySelector<HTMLElement>('.v2-lk__navbar')!;
      const header = container.querySelector<HTMLElement>('.v2-lk__header')!;
      const exit = container.querySelector<HTMLElement>('.v2-lk__exitbtn')!;
      const labels = [...container.querySelectorAll<HTMLElement>('.v2-lk__applabel')];

      expect(status, combo.name).toBeTruthy();
      expect(nav, combo.name).toBeTruthy();
      expect(header, combo.name).toBeTruthy();
      expect(exit, combo.name).toBeTruthy();
      expect(labels.length, combo.name).toBeGreaterThan(0);

      // Header sits strictly below status bar and has line-height >= font-size.
      expect(pxNum(header.style.top), `${combo.name}: header below status bar`).toBeGreaterThanOrEqual(
        pxNum(status.style.height),
      );
      expect(pxNum(header.style.lineHeight), `${combo.name}: header lineHeight >= fontSize`).toBeGreaterThanOrEqual(
        pxNum(header.style.fontSize),
      );

      // Every app label box is at least as tall as its own line-height (no vertical clipping).
      for (const label of labels) {
        expect(pxNum(label.style.height), `${combo.name}: label box >= lineHeight`).toBeGreaterThanOrEqual(
          pxNum(label.style.lineHeight),
        );
      }

      // Exit button stays strictly above the navbar with breathing room, single-line, and tall enough for its text.
      const navH = pxNum(nav.style.height);
      const exitBottom = pxNum(exit.style.bottom);
      const exitH = pxNum(exit.style.height);
      const exitFont = pxNum(exit.style.fontSize);
      expect(exitBottom, `${combo.name}: exit clears navbar`).toBeGreaterThanOrEqual(navH + 6);
      expect(exitH, `${combo.name}: exit pill taller than text`).toBeGreaterThanOrEqual(exitFont + 8);
      expect(exit.style.lineHeight, `${combo.name}: exit lineHeight=1`).toBe('1');

      // Hardware side buttons are decorative (aria-hidden) and carry no native title=.
      for (const btn of container.querySelectorAll('.v2-lk__hwbtn')) {
        expect(btn.getAttribute('title')).toBeNull();
      }
    }
  });

  it('reserves exit-button clearance for a dense 14-app SMALL grid in phone landscape with zero label overlap', () => {
    const manyApps = Array.from({ length: 14 }, (_, i) => `App ${i + 1}`);
    const { container } = render(
      <LiveKioskPolicyPreview
        draft={{ ...DRAFT, iconSize: 'SMALL' }}
        colours={COLOURS}
        appNames={manyApps}
      />,
    );

    // Rotate to phone landscape (the tightest vertical envelope).
    fireEvent.click(screen.getByRole('button', { name: 'Rotate' }));

    const screenEl = container.querySelector<HTMLElement>('.v2-lk__screen')!;
    const appsEl = container.querySelector<HTMLElement>('.v2-lk__apps')!;
    const exitEl = container.querySelector<HTMLElement>('.v2-lk__exitbtn')!;
    const labels = [...container.querySelectorAll<HTMLElement>('.v2-lk__applabel')];

    expect(appsEl).toBeTruthy();
    expect(labels.length).toBeGreaterThan(0);

    const screenH = pxNum(screenEl.style.height);
    const appsTop = pxNum(appsEl.style.top);
    const appsBottom = pxNum(appsEl.style.bottom);
    const exitBottom = pxNum(exitEl.style.bottom);
    const exitH = pxNum(exitEl.style.height);
    const exitTop = screenH - exitBottom - exitH;

    // App viewport ends strictly above the Exit button.
    expect(screenH - appsBottom).toBeLessThanOrEqual(exitTop);

    // Every rendered app label stays completely inside the viewport and strictly above the Exit button.
    for (const label of labels) {
      const labelBottom = appsTop + pxNum(label.style.top) + pxNum(label.style.height);
      expect(labelBottom).toBeLessThanOrEqual(exitTop);
    }
  });
});
