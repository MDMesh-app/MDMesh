import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { PolicyHazard } from '../data/configFields';
import { render } from '../test/render';
import { PolicyHazardBanner } from './PolicyHazardBanner';

describe('PolicyHazardBanner', () => {
  it.each<[PolicyHazard, RegExp]>([
    ['adb', /ADB recovery over USB/],
    ['usb', /USB data signaling/],
    ['lockout', /block local access/],
    ['clock', /HTTPS certificates/],
  ])('renders a warning callout for %s hazards', (hazard, expected) => {
    const { container } = render(<PolicyHazardBanner hazard={hazard} />);
    expect(screen.getByText(expected)).toBeTruthy();
    expect(container.querySelector('.v2-callout--warn')).not.toBeNull();
  });
});
