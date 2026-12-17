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
});
