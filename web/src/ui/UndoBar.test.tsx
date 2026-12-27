import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { IntlRoot } from '../i18n/IntlRoot';
import { UndoProvider, useUndo } from './UndoBar';

describe('UndoBar', () => {
  it('does not dismiss a newer undo offer when an earlier async onUndo finishes', async () => {
    let finishFirst!: () => void;
    const firstHeld = new Promise<void>((r) => {
      finishFirst = r;
    });

    function Controls() {
      const undo = useUndo();
      return (
        <>
          <button
            type="button"
            onClick={() =>
              undo.show({
                title: 'First move',
                onUndo: () => firstHeld,
              })
            }
          >
            Show first
          </button>
          <button
            type="button"
            onClick={() =>
              undo.show({
                title: 'Second move',
                onUndo: () => {},
              })
            }
          >
            Show second
          </button>
        </>
      );
    }

    render(
      <IntlRoot>
        <UndoProvider>
          <Controls />
        </UndoProvider>
      </IntlRoot>,
    );

    fireEvent.click(screen.getByRole('button', { name: 'Show first' }));
    expect(screen.getByText('First move')).toBeTruthy();

    // Start async undo on First move.
    fireEvent.click(screen.getByRole('button', { name: 'Undo' }));

    // While First move's onUndo is still pending, a newer action triggers Second move.
    fireEvent.click(screen.getByRole('button', { name: 'Show second' }));
    expect(screen.getByText('Second move')).toBeTruthy();

    // Now First move's onUndo resolves: Second move must remain visible and usable.
    await act(async () => {
      finishFirst();
      await Promise.resolve();
    });

    await waitFor(() => expect(screen.getByText('Second move')).toBeTruthy());
    expect(screen.getByRole('button', { name: 'Undo' })).toHaveProperty('disabled', false);
  });
});
