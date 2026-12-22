import { fireEvent, screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { ConfigSync } from './DeviceCells';
import { Toggletip } from './Toggletip';
import { render } from '../test/render';
import { AgentTag } from '../pages/configurations/controls';

const EXPLAINED = 'Needs agent 0.5.0 or later. Older agents ignore it.';

describe('Toggletip', () => {
  it('on the config editor’s agent tag: a button named by its text, described by its explanation before it opens', () => {
    render(<AgentTag version="0.5.0" />);
    const button = screen.getByRole('button', { name: 'Agent 0.5+' });
    // A native button: Enter and Space click it, the way a tap does.
    expect(button.tagName).toBe('BUTTON');
    expect(button.getAttribute('type')).toBe('button');
    expect(button.getAttribute('aria-expanded')).toBe('false');
    // It opens a tooltip, so it doesn't announce the dialog Popover's trigger would.
    expect(button.hasAttribute('aria-haspopup')).toBe(false);
    expect(document.getElementById(button.getAttribute('aria-describedby')!)?.textContent).toBe(EXPLAINED);
    expect(screen.queryByRole('tooltip')).toBeNull();
  });

  it('opens on a click, keeps focus on the button, and Escape closes it', async () => {
    render(<Toggletip content={EXPLAINED}>Agent 0.5+</Toggletip>);
    const button = screen.getByRole('button', { name: 'Agent 0.5+' });
    button.focus();
    fireEvent.click(button);
    expect((await screen.findByRole('tooltip')).textContent).toBe(EXPLAINED);
    expect(button.getAttribute('aria-expanded')).toBe('true');
    expect(document.activeElement).toBe(button);
    fireEvent.keyDown(button, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('tooltip')).toBeNull());
    expect(document.activeElement).toBe(button);
    expect(button.getAttribute('aria-expanded')).toBe('false');
  });

  it('a second click closes it', async () => {
    render(<Toggletip content={EXPLAINED}>Agent 0.5+</Toggletip>);
    const button = screen.getByRole('button', { name: 'Agent 0.5+' });
    fireEvent.click(button);
    await screen.findByRole('tooltip');
    fireEvent.click(button);
    await waitFor(() => expect(screen.queryByRole('tooltip')).toBeNull());
  });

  it('keeps clicks to itself inside a clickable row', async () => {
    const onRow = vi.fn();
    render(
      <div onClick={onRow}>
        <Toggletip content={EXPLAINED}>Agent 0.5+</Toggletip>
      </div>,
    );
    fireEvent.click(screen.getByRole('button', { name: 'Agent 0.5+' }));
    const tip = await screen.findByRole('tooltip');
    expect(onRow).not.toHaveBeenCalled();
    fireEvent.click(tip);
    expect(onRow).not.toHaveBeenCalled();
  });

  it('on the Devices table’s quiet sync dot: named by what it means, which a tap shows', async () => {
    render(<ConfigSync name="Managed Launcher" sync="inSync" />);
    const dot = screen.getByRole('button', { name: 'In sync' });
    // The bubble only repeats the name, so it is no description.
    expect(dot.hasAttribute('aria-describedby')).toBe(false);
    fireEvent.click(dot);
    expect((await screen.findByRole('tooltip')).textContent).toBe('In sync');
  });
});
