import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { render } from '../../test/render';
import { DeviceBrandingPreview } from './DeviceBrandingPreview';

describe('DeviceBrandingPreview', () => {
  it('shows honest muted fallbacks when branding fields are blank or whitespace-only', () => {
    render(
      <DeviceBrandingPreview
        organizationName="   "
        lockScreenInfo=""
        shortSupportMessage={undefined}
        longSupportMessage="  "
      />,
    );

    const preview = screen.getByRole('complementary', { name: 'Live Android device branding preview' });
    const lock = preview.querySelector('.v2-brandprev__lock')!;
    const org = preview.querySelector('.v2-brandprev__org')!;
    const shortSupport = preview.querySelector('.v2-brandprev__support')!;
    const longSupport = preview.querySelector('.v2-brandprev__admin-v')!;

    expect(lock.textContent).toBe('No lock-screen text set');
    expect(lock.classList.contains('is-empty')).toBe(true);
    expect(org.textContent).toBe('Managed by your organization');
    expect(org.classList.contains('is-empty')).toBe(true);
    expect(shortSupport.textContent).toBe('Default system blocked-action notice');
    expect(shortSupport.classList.contains('is-empty')).toBe(true);
    expect(longSupport.textContent).toBe('Default Device Admin details text');
    expect(longSupport.classList.contains('is-empty')).toBe(true);
  });

  it('reflects live branding edits and trims surrounding whitespace', () => {
    const { rerender } = render(
      <DeviceBrandingPreview
        organizationName="  Northwind Schools  "
        lockScreenInfo="Return to Library Desk"
        shortSupportMessage="Call IT ext. 4100"
        longSupportMessage="Managed by Northwind IT. Email help@northwind.example."
      />,
    );

    const preview = screen.getByRole('complementary', { name: 'Live Android device branding preview' });
    const lock = preview.querySelector('.v2-brandprev__lock')!;
    const org = preview.querySelector('.v2-brandprev__org')!;
    const shortSupport = preview.querySelector('.v2-brandprev__support')!;
    const longSupport = preview.querySelector('.v2-brandprev__admin-v')!;

    expect(org.textContent).toBe('Managed by Northwind Schools');
    expect(org.classList.contains('is-empty')).toBe(false);
    expect(lock.textContent).toBe('Return to Library Desk');
    expect(lock.classList.contains('is-empty')).toBe(false);
    expect(shortSupport.textContent).toBe('Call IT ext. 4100');
    expect(shortSupport.classList.contains('is-empty')).toBe(false);
    expect(longSupport.textContent).toBe('Managed by Northwind IT. Email help@northwind.example.');
    expect(longSupport.classList.contains('is-empty')).toBe(false);

    rerender(
      <DeviceBrandingPreview
        organizationName=""
        lockScreenInfo="Room 204 cart"
        shortSupportMessage=""
        longSupportMessage=""
      />,
    );

    expect(org.textContent).toBe('Managed by your organization');
    expect(org.classList.contains('is-empty')).toBe(true);
    expect(lock.textContent).toBe('Room 204 cart');
    expect(lock.classList.contains('is-empty')).toBe(false);
  });
});
