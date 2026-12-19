import { fireEvent, screen } from '@testing-library/react';
import { useState } from 'react';
import { describe, expect, it } from 'vitest';
import { render } from '../test/render';
import { BulkSelectionBar } from './BulkSelectionBar';

function List() {
  const [selected, setSelected] = useState(false);
  return (
    <>
      <input type="checkbox" aria-label="Select WH-1" checked={selected} onChange={(e) => setSelected(e.target.checked)} />
      <BulkSelectionBar open={selected} count={selected ? 1 : 0} onClear={() => setSelected(false)}>
        <button type="button">Run action</button>
      </BulkSelectionBar>
    </>
  );
}

describe('BulkSelectionBar', () => {
  // Clear switched the bar off under focus, so focus fell to the page body and the next Tab started over.
  it('gives focus back to where it came from when Clear closes it', () => {
    render(<List />);
    const row = screen.getByRole('checkbox', { name: 'Select WH-1' });
    row.focus();
    fireEvent.click(row);
    const clear = screen.getByRole('button', { name: 'Clear' });
    clear.focus();
    fireEvent.click(clear);
    expect(document.activeElement).toBe(row);
  });
});
