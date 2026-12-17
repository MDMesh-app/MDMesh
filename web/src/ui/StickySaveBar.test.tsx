import type { ReactNode } from 'react';
import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { StickySaveBar } from './StickySaveBar';
import { render } from '../test/render';

const noop = () => {};

describe('StickySaveBar', () => {
  // An empty sentence slot still took its share of the row and pushed the buttons under the count.
  it('renders no sentence slot when there is no message', () => {
    render(<StickySaveBar count={1} onDiscard={noop} onSave={noop} />);
    const bar = screen.getByRole('region', { name: 'Unsaved changes' });
    expect(bar.querySelector('.v2-savebar__msg')).toBeNull();
    expect(screen.getByRole('button', { name: 'Save and apply' })).toBeTruthy();
  });

  it('shows the sentence when there is one', () => {
    render(<StickySaveBar count={2} message="No device uses this configuration yet." onDiscard={noop} onSave={noop} />);
    const bar = screen.getByRole('region', { name: 'Unsaved changes' });
    expect(bar.querySelector('.v2-savebar__msg')?.textContent).toBe('No device uses this configuration yet.');
    expect(bar.textContent).toContain('2 unsaved changes');
  });

  // A long sentence takes its own row at a wider bar than a short one, so neither runs past two lines.
  it('marks a long sentence, or one that is not plain text, as long', () => {
    const long =
      'All 12 devices using this configuration have agents too old for configuration sync, so they do not pick up changes until the agent is updated.';
    const cases: [ReactNode, boolean][] = [
      [undefined, false],
      ['No device uses this configuration yet.', false],
      ['Kiosk settings change on 12 devices. They re-apply kiosk at the next check-in.', false], // 78
      // 89 and 91: up to three lines beside the buttons at 43.5rem, so they count as long.
      ['Kiosk settings change on the devices that use this configuration, at their next check-in.', true],
      ['Kiosk settings change on 1,234 devices of this configuration. They re-apply it at check-in.', true],
      [long, true],
      [<b key="b">Saving is off.</b>, true],
    ];
    for (const [message, expected] of cases) {
      const { unmount } = render(<StickySaveBar count={1} message={message} onDiscard={noop} onSave={noop} />);
      const bar = screen.getByRole('region', { name: 'Unsaved changes' });
      expect(bar.classList.contains('v2-savebar--long'), String(message)).toBe(expected);
      unmount();
    }
  });
});
