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

describe('LiveKioskPolicyPreview kiosk title states', () => {
  it('renders custom policies.kioskTitle in the launcher header and posture summary when kiosk is on', () => {
    const { container } = render(
      <LiveKioskPolicyPreview
        draft={{ ...DRAFT, kioskMode: true, policies: { kioskTitle: 'Store #42 POS' } }}
        colours={COLOURS}
        appNames={APPS}
      />,
    );

    const header = container.querySelector<HTMLElement>('.v2-lk__header');
    expect(header?.textContent).toBe('Store #42 POS');
    expect(screen.getAllByText('Store #42 POS').length).toBeGreaterThanOrEqual(2);
  });

  it('falls back to the default MDMesh Kiosk header when policies.kioskTitle is absent and hides header when empty string', () => {
    const { container, rerender } = render(
      <LiveKioskPolicyPreview
        draft={{ ...DRAFT, kioskMode: true, policies: {} }}
        colours={COLOURS}
        appNames={APPS}
      />,
    );

    expect(container.querySelector<HTMLElement>('.v2-lk__header')?.textContent).toBe('MDMesh Kiosk');
    expect(screen.getByText('Default (MDMesh Kiosk)')).toBeTruthy();
    const defaultAppsTop = pxNum(container.querySelector<HTMLElement>('.v2-lk__apps')!.style.top);

    rerender(
      <LiveKioskPolicyPreview
        draft={{ ...DRAFT, kioskMode: true, policies: { kioskTitle: '' } }}
        colours={COLOURS}
        appNames={APPS}
      />,
    );

    expect(container.querySelector('.v2-lk__header')).toBeNull();
    expect(screen.getAllByText('Hidden').length).toBeGreaterThanOrEqual(1);
    const hiddenAppsTop = pxNum(container.querySelector<HTMLElement>('.v2-lk__apps')!.style.top);
    expect(hiddenAppsTop).toBeLessThan(defaultAppsTop);
  });

  it('renders the kiosk-off state without a launcher header or custom title when kioskMode is false', () => {
    const { container } = render(
      <LiveKioskPolicyPreview
        draft={{ ...DRAFT, kioskMode: false, policies: { kioskTitle: 'Store #42 POS' } }}
        colours={COLOURS}
        appNames={APPS}
      />,
    );

    expect(container.querySelector('.v2-lk__header')).toBeNull();
    expect(container.querySelector('.v2-lk__launcher')).toBeNull();
    expect(screen.queryByText('Store #42 POS')).toBeNull();
    expect(screen.getByText('Kiosk mode is off')).toBeTruthy();
    expect(screen.getByText('Not applied (kiosk off)')).toBeTruthy();
  });
});
