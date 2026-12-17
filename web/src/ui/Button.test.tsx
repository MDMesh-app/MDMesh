// A pending Button keeps focus and its label's width and ignores clicks; a disabled one can say why. An IconButton is
// bare unless it stands alone beside text buttons.
import { useState } from 'react';
import { fireEvent, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { Button, IconButton } from './Button';
import { Menu } from './Menu';
import { render } from '../test/render';

/** A form whose Save goes pending until the test answers it, as a page's save does. */
function SaveForm({ onSubmit }: { onSubmit: () => void }) {
  const [busy, setBusy] = useState(false);
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        onSubmit();
        setBusy(true);
      }}
    >
      <input aria-label="Name" />
      <Button type="submit" pending={busy} pendingLabel="Saving…">
        Save
      </Button>
      <Button onClick={() => setBusy(false)}>Done</Button>
    </form>
  );
}

describe('Button pending', () => {
  it('keeps focus while pending, so Tab goes on from the button and not from the top of the page', () => {
    render(<SaveForm onSubmit={() => undefined} />);
    const save = screen.getByRole('button', { name: 'Save' });
    save.focus();
    fireEvent.click(save);
    expect(document.activeElement).toBe(save);
    expect(save.hasAttribute('disabled')).toBe(false);
    expect(save.getAttribute('aria-disabled')).toBe('true');
  });

  it('names itself by the label it shows: the pending one while pending', () => {
    render(<SaveForm onSubmit={() => undefined} />);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    const pending = screen.getByRole('button', { name: 'Saving…' });
    // Both labels stay in the button (one hidden), so it keeps the wider one's width.
    expect(pending.textContent).toBe('SaveSaving…');
    fireEvent.click(screen.getByRole('button', { name: 'Done' }));
    expect(screen.getByRole('button', { name: 'Save' })).toBe(pending);
  });

  it('ignores clicks and a form’s submit while pending', () => {
    const onSubmit = vi.fn();
    render(<SaveForm onSubmit={onSubmit} />);
    const save = screen.getByRole('button', { name: 'Save' });
    fireEvent.click(save);
    fireEvent.click(save);
    fireEvent.click(save);
    expect(onSubmit).toHaveBeenCalledTimes(1);
  });

  it('runs no onClick while pending', () => {
    const onClick = vi.fn();
    render(
      <Button pending onClick={onClick}>
        Sync now
      </Button>,
    );
    fireEvent.click(screen.getByRole('button', { name: 'Sync now' }));
    expect(onClick).not.toHaveBeenCalled();
  });
});

describe('Button disabledReason', () => {
  it('describes a disabled button with its reason', () => {
    render(
      <Button disabled disabledReason="Pick a configuration.">
        Move
      </Button>,
    );
    const move = screen.getByRole('button', { name: 'Move' });
    const described = move.getAttribute('aria-describedby');
    expect(described && document.getElementById(described)?.textContent).toBe('Pick a configuration.');
  });

  it('says nothing once the button is enabled', () => {
    render(<Button disabledReason="Pick a configuration.">Move</Button>);
    expect(screen.getByRole('button', { name: 'Move' }).hasAttribute('aria-describedby')).toBe(false);
  });
});

describe('IconButton filled', () => {
  it('is bare by default and filled only when asked, also as a menu trigger', () => {
    render(
      <>
        <IconButton label="Rename">x</IconButton>
        <IconButton label="Sync" filled>x</IconButton>
        <Menu label="More actions" iconFilled items={[{ key: 'ring', label: 'Ring', onSelect: () => {} }]} />
      </>,
    );
    expect(screen.getByRole('button', { name: 'Rename' }).classList.contains('v2-iconbtn--filled')).toBe(false);
    expect(screen.getByRole('button', { name: 'Sync' }).classList.contains('v2-iconbtn--filled')).toBe(true);
    expect(screen.getByRole('button', { name: 'More actions' }).classList.contains('v2-iconbtn--filled')).toBe(true);
  });
});
