import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ConfigSync } from './DeviceCells';
import { Toggletip } from './Toggletip';
import { HOVER_DELAY_MS } from './Tooltip';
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

describe('Toggletip that opens on hover', () => {
  afterEach(() => vi.useRealTimers());
  const mouse = { pointerType: 'mouse' };
  function setup() {
    vi.useFakeTimers();
    render(
      <Toggletip content={EXPLAINED} hover>
        Live
      </Toggletip>,
    );
    return screen.getByRole('button', { name: 'Live' });
  }
  const wait = (ms: number) => act(() => vi.advanceTimersByTime(ms));
  const tip = () => screen.queryByRole('tooltip');
  /** Closes it, then lets Radix hand the focus over, which it does a tick after the bubble has gone. */
  const closes = async () => {
    await wait(500);
    expect(tip()).toBeNull();
    await wait(1);
  };

  it('opens after a tooltip’s delay under the mouse, and closes when the mouse leaves', async () => {
    const button = setup();
    fireEvent.pointerEnter(button, mouse);
    await wait(HOVER_DELAY_MS - 1);
    expect(tip()).toBeNull();
    await wait(1);
    expect(tip()?.textContent).toBe(EXPLAINED);
    fireEvent.pointerLeave(button, mouse);
    await wait(500);
    expect(tip()).toBeNull();
  });

  it('stays open while the mouse moves on to the bubble', async () => {
    const button = setup();
    fireEvent.pointerEnter(button, mouse);
    await wait(HOVER_DELAY_MS);
    fireEvent.pointerLeave(button, mouse);
    fireEvent.pointerEnter(tip()!, mouse);
    await wait(500);
    expect(tip()).not.toBeNull();
    fireEvent.pointerLeave(tip()!, mouse);
    await wait(500);
    expect(tip()).toBeNull();
  });

  it('a click while it is open under the mouse keeps it open after the mouse leaves', async () => {
    const button = setup();
    fireEvent.pointerEnter(button, mouse);
    await wait(HOVER_DELAY_MS);
    fireEvent.click(button);
    fireEvent.pointerLeave(button, mouse);
    await wait(500);
    expect(tip()?.textContent).toBe(EXPLAINED);
    expect(button.getAttribute('aria-expanded')).toBe('true');
    fireEvent.click(button);
    await wait(500);
    expect(tip()).toBeNull();
  });

  it('leaves the focus on another control when the mouse opened it and closes it', async () => {
    const button = setup();
    const other = document.body.appendChild(document.createElement('button'));
    try {
      other.focus();
      fireEvent.pointerEnter(button, mouse);
      await wait(HOVER_DELAY_MS);
      expect(tip()).not.toBeNull();
      fireEvent.pointerLeave(button, mouse);
      await closes();
      expect(document.activeElement).toBe(other);
      // Escape closes it too, from wherever the focus is.
      fireEvent.pointerEnter(button, mouse);
      await wait(HOVER_DELAY_MS);
      fireEvent.keyDown(other, { key: 'Escape' });
      await closes();
      expect(document.activeElement).toBe(other);
    } finally {
      other.remove();
    }
  });

  it.each([
    ['clicked open', false],
    ['clicked while the mouse had it open', true],
  ])('gives the focus back to its button after it was %s', async (_how, hovering) => {
    const button = setup();
    if (hovering) {
      fireEvent.pointerEnter(button, mouse);
      await wait(HOVER_DELAY_MS);
    }
    fireEvent.click(button);
    expect(document.activeElement).not.toBe(button);
    fireEvent.keyDown(tip()!, { key: 'Escape' });
    await closes();
    expect(document.activeElement).toBe(button);
  });

  it('gives the focus to its button when the bubble that closes had it', async () => {
    const button = setup();
    fireEvent.pointerEnter(button, mouse);
    await wait(HOVER_DELAY_MS);
    tip()!.focus();
    expect(document.activeElement).toBe(tip());
    fireEvent.pointerLeave(button, mouse);
    await closes();
    expect(document.activeElement).toBe(button);
  });

  it('leaves the mouse out of it once clicked open, and a finger only taps', async () => {
    const button = setup();
    fireEvent.pointerEnter(button, { pointerType: 'touch' });
    await wait(1000);
    expect(tip()).toBeNull();
    fireEvent.click(button);
    expect(tip()).not.toBeNull();
    fireEvent.pointerLeave(button, mouse);
    await wait(500);
    expect(tip()).not.toBeNull();
  });
});
