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
    const kiosk = 'Kiosk settings change on the devices that use this configuration, at their next check-in.';
    const cases: [ReactNode, boolean][] = [
      [undefined, false],
      ['No device uses this configuration yet.', false],
      [kiosk, false],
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
